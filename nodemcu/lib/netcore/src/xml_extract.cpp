#include "xml_extract.h"

#include <stdlib.h>
#include <string.h>

#include "text.h"

namespace netcore {

void XmlExtractor::reset(const char* const* tags, uint8_t count) {
  tags_ = tags;
  count_ = count > kMaxTags ? kMaxTags : count;
  state_ = State::Text;
  name_len_ = 0;
  closing_ = false;
  quote_ = 0;
  prev_ = 0;
  capture_ = -1;
  space_pending_ = false;
  entity_len_ = 0;
  in_entity_ = false;
  for (uint8_t i = 0; i < kMaxTags; i++) {
    values_[i][0] = 0;
    lens_[i] = 0;
    found_[i] = false;
  }
}

bool XmlExtractor::complete() const {
  for (uint8_t i = 0; i < count_; i++) {
    if (!found_[i]) return false;
  }
  return true;
}

void XmlExtractor::put(char c) {
  if (capture_ < 0) return;
  uint8_t i = uint8_t(capture_);
  if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
    if (lens_[i] > 0) space_pending_ = true;  // ведущие пробелы не нужны
    return;
  }
  if (space_pending_) {
    space_pending_ = false;
    if (lens_[i] < kMaxValue) values_[i][lens_[i]++] = ' ';
  }
  if (lens_[i] < kMaxValue) values_[i][lens_[i]++] = (uint8_t(c) < 0x20) ? ' ' : c;
}

void XmlExtractor::flushEntity() {
  entity_[entity_len_] = 0;
  in_entity_ = false;
  const char* e = entity_;
  char c = 0;
  if (!strcmp(e, "amp")) c = '&';
  else if (!strcmp(e, "lt")) c = '<';
  else if (!strcmp(e, "gt")) c = '>';
  else if (!strcmp(e, "quot")) c = '"';
  else if (!strcmp(e, "apos")) c = '\'';
  if (c) {
    put(c);
    return;
  }
  if (e[0] == '#') {
    long v = (e[1] == 'x' || e[1] == 'X') ? strtol(e + 2, nullptr, 16) : strtol(e + 1, nullptr, 10);
    // Кодовую точку записываем в UTF-8.
    if (v > 0 && v < 0x80) {
      put(char(v));
    } else if (v >= 0x80 && v < 0x800) {
      put(char(0xC0 | (v >> 6)));
      put(char(0x80 | (v & 0x3F)));
    } else if (v >= 0x800 && v < 0x10000) {
      put(char(0xE0 | (v >> 12)));
      put(char(0x80 | ((v >> 6) & 0x3F)));
      put(char(0x80 | (v & 0x3F)));
    }
    return;
  }
  // Неизвестная сущность — оставляем как есть.
  put('&');
  for (uint8_t k = 0; k < entity_len_; k++) put(entity_[k]);
  put(';');
}

void XmlExtractor::finishCapture() {
  if (capture_ < 0) return;
  if (in_entity_) flushEntity();
  uint8_t i = uint8_t(capture_);
  values_[i][lens_[i]] = 0;
  utf8DropIncomplete(values_[i]);
  lens_[i] = uint16_t(strlen(values_[i]));
  if (lens_[i] > 0) found_[i] = true;  // пустой элемент не мешает следующему вхождению
  capture_ = -1;
  space_pending_ = false;
}

void XmlExtractor::tagEnd(bool self_closing) {
  state_ = State::Text;
  if (closing_ || self_closing) return;
  name_[name_len_] = 0;
  for (uint8_t i = 0; i < count_; i++) {
    if (!found_[i] && equalsIgnoreCase(name_, tags_[i])) {
      capture_ = int8_t(i);
      lens_[i] = 0;
      space_pending_ = false;
      state_ = State::Capture;
      return;
    }
  }
}

void XmlExtractor::feed(const char* data, size_t len) {
  for (size_t k = 0; k < len; k++) {
    char c = data[k];
    switch (state_) {
      case State::Capture:
        if (c == '<') {
          finishCapture();
          state_ = State::Lt;
        } else if (in_entity_) {
          if (c == ';') {
            flushEntity();
          } else if (entity_len_ < sizeof(entity_) - 1) {
            entity_[entity_len_++] = c;
          } else {
            flushEntity();  // слишком длинная — не сущность
          }
        } else if (c == '&') {
          in_entity_ = true;
          entity_len_ = 0;
        } else {
          put(c);
        }
        break;
      case State::Text:
        if (c == '<') state_ = State::Lt;
        break;
      case State::Lt:
        name_len_ = 0;
        closing_ = false;
        quote_ = 0;
        if (c == '/') {
          closing_ = true;
          state_ = State::Name;
        } else if (c == '!' || c == '?') {
          state_ = State::Skip;
        } else if (c == '<') {
          state_ = State::Lt;
        } else if (c == '>' || c == ' ') {
          state_ = State::Text;
        } else {
          name_[name_len_++] = c;
          state_ = State::Name;
        }
        break;
      case State::Name:
        if (c == ':') {
          name_len_ = 0;  // отбрасываем namespace-префикс
        } else if (c == '>') {
          tagEnd(false);
        } else if (c == '/' || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
          state_ = State::Attrs;
        } else if (name_len_ < sizeof(name_) - 1) {
          name_[name_len_++] = c;
        }
        break;
      case State::Attrs:
        if (quote_) {
          if (c == quote_) quote_ = 0;
        } else if (c == '"' || c == '\'') {
          quote_ = c;
        } else if (c == '>') {
          tagEnd(prev_ == '/');
        }
        break;
      case State::Skip:
        if (c == '>') state_ = State::Text;
        break;
    }
    prev_ = c;
  }
}

}  // namespace netcore
