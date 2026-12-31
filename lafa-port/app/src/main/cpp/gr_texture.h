#pragma once
#include <cstdint>
namespace gr_texture {
struct Request { int64_t id; int rotation; float zoom; };
struct Scope {
    Request previous;
    explicit Scope(int64_t identity, int rotation, float zoom);
    ~Scope();
};
void apply(uint16_t *y, int width, int height, int pitch);
}
