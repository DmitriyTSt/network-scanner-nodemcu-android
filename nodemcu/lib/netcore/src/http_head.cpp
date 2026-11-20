#include "http_head.h"

#include <stdlib.h>
#include <string.h>

#include "text.h"

namespace netcore {
namespace {

char lower(char c) { return (c >= 'A' && c <= 'Z') ? char(c - 'A' + 'a') : c; }

// Нормализует значение в поле фиксированного размера.
void setField(char* dst, const char* src, size_t len) {
  char tmp[192];
  copyText(tmp, sizeof(tmp), src, len);
  utf8Sanitize(tmp);
  collapseSpaces(tmp);
  utf8Truncate(tmp, HttpHead::kMaxField);
  strcpy(dst, tmp);
}

}  // namespace

void decodeHtmlEntities(char* s) {
  size_t w = 0;
  for (size_t r = 0; s[r];) {
    if (s[r] == '&') {
      const char* semi = strchr(s + r, ';');
      size_t n = semi ? size_t(semi - (s + r)) : 0;
      char rep = 0;
      if (semi && n <= 8) {
        const char* e = s + r + 1;
        if (!strncmp(e, "amp;", 4)) rep = '&';
        else if (!strncmp(e, "lt;", 3)) rep = '<';
        else if (!strncmp(e, "gt;", 3)) rep = '>';
        else if (!strncmp(e, "quot;", 5)) rep = '"';
        else if (!strncmp(e, "apos;", 5)) rep = '\'';
        else if (!strncmp(e, "nbsp;", 5)) rep = ' ';
        else if (e[0] == '#') {
          long v = (e[1] == 'x' || e[1] == 'X') ? strtol(e + 2, nullptr, 16) : strtol(e + 1, nullptr, 10);
          if (v >= 0x20 && v < 0x7F) rep = char(v);
        }
      }
      if (rep) {
        s[w++] = rep;
        r += n + 1;
        continue;
      }
    }
    s[w++] = s[r++];
  }
  s[w] = 0;
}

void HttpHead::reset() {
  state_ = State::StatusLine;
  line_len_ = 0;
  status_ = 0;
  server_[0] = location_[0] = realm_[0] = title_[0] = 0;
  raw_len_ = 0;
  body_bytes_ = 0;
  match_ = 0;
}

void HttpHead::feed(const char* data, size_t len) {
  for (size_t i = 0; i < len && state_ != State::Done; i++) {
    char c = data[i];
    if (state_ == State::StatusLine || state_ == State::Headers) {
      putLine(c);
    } else {
      bodyByte(c);
    }
  }
}

void HttpHead::finish() {
  if (state_ == State::StatusLine || state_ == State::Headers) {
    if (line_len_ > 0) endLine();
  } else if (state_ == State::Title) {
    endTitle();
  }
  state_ = State::Done;
}

void HttpHead::putLine(char c) {
  if (c == '\n') {
    endLine();
    return;
  }
  if (c == '\r') return;
  if (line_len_ + 1 < sizeof(line_)) line_[line_len_++] = c;  // длинные строки обрезаются
}

void HttpHead::endLine() {
  line_[line_len_] = 0;
  size_t len = line_len_;
  line_len_ = 0;
  if (state_ == State::StatusLine) {
    // "HTTP/1.1 200 OK"; не HTTP — дальше не читаем.
    if (strncmp(line_, "HTTP/", 5) != 0) {
      state_ = State::Done;
      return;
    }
    const char* sp = strchr(line_, ' ');
    int code = sp ? atoi(sp + 1) : 0;
    if (code < 100 || code > 999) {
      state_ = State::Done;
      return;
    }
    status_ = code;
    state_ = State::Headers;
    return;
  }
  if (len == 0) {
    state_ = State::Body;
    return;
  }
  char* colon = strchr(line_, ':');
  if (!colon) return;
  *colon = 0;
  const char* value = colon + 1;
  while (*value == ' ' || *value == '\t') value++;
  header(line_, value);
}

void HttpHead::header(const char* name, const char* value) {
  if (equalsIgnoreCase(name, "server")) {
    if (!server_[0]) setField(server_, value, strlen(value));
  } else if (equalsIgnoreCase(name, "location")) {
    if (!location_[0]) setField(location_, value, strlen(value));
  } else if (equalsIgnoreCase(name, "www-authenticate")) {
    // Basic realm="TP-LINK Wireless N Router WR841N" — модель часто только здесь.
    if (realm_[0]) return;
    const char* p = value;
    for (; *p; p++) {
      if (startsWithIgnoreCase(p, "realm=")) break;
    }
    if (!*p) return;
    p += 6;
    bool quoted = *p == '"';
    if (quoted) p++;
    const char* end = p;
    while (*end && (quoted ? *end != '"' : (*end != ',' && *end != ' '))) end++;
    setField(realm_, p, size_t(end - p));
  }
}

void HttpHead::bodyByte(char c) {
  body_bytes_++;
  if (state_ == State::Body) {
    static const char kTag[] = "<title";
    if (lower(c) == kTag[match_]) {
      if (++match_ == sizeof(kTag) - 1) {
        match_ = 0;
        state_ = State::TitleTag;
      }
    } else {
      match_ = (c == '<') ? 1 : 0;
    }
  } else if (state_ == State::TitleTag) {
    if (c == '>') state_ = State::Title;
  } else if (state_ == State::Title) {
    if (c == '<') {
      endTitle();
      state_ = State::Done;
      return;
    }
    if (raw_len_ + 1 < sizeof(raw_title_)) raw_title_[raw_len_++] = c;
  }
  if (body_bytes_ >= kMaxBodyScan && state_ != State::Done) {
    if (state_ == State::Title) endTitle();
    state_ = State::Done;
  }
}

void HttpHead::endTitle() {
  raw_title_[raw_len_] = 0;
  // Переводы строк и табы — пробелы (их схлопнет setField), затем сущности.
  for (size_t i = 0; i < raw_len_; i++) {
    if (raw_title_[i] == '\r' || raw_title_[i] == '\n' || raw_title_[i] == '\t') raw_title_[i] = ' ';
  }
  decodeHtmlEntities(raw_title_);
  setField(title_, raw_title_, strlen(raw_title_));
}

}  // namespace netcore
