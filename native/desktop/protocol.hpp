#pragma once

#include <cstddef>
#include <cstdint>

namespace deskboxnt::desktop {

constexpr std::uint32_t kMagic = 0x544E4244;  // "DBNT" in little-endian memory.
constexpr std::uint16_t kMajorVersion = 1;
constexpr std::uint16_t kMinorVersion = 0;
constexpr std::uint32_t kMaxPayloadBytes = 1024u * 1024u;

enum class MessageType : std::uint16_t {
    Hello = 1,
    DisplayConfig = 2,
    DisplayAck = 3,
    InputEvent = 4,
    FrameReady = 5,
    SessionStop = 6,
    Error = 7,
};

struct Header {
    std::uint32_t magic;
    std::uint16_t major;
    std::uint16_t minor;
    MessageType type;
    std::uint16_t flags;
    std::uint32_t payload_bytes;
    std::uint64_t sequence;
};
static_assert(sizeof(Header) == 24);
static_assert(offsetof(Header, sequence) == 16);

struct DisplayConfig {
    std::uint32_t width;
    std::uint32_t height;
    std::uint32_t dpi;
    std::uint32_t refresh_millihertz;
    std::uint32_t generation;
    std::uint32_t orientation_degrees;
};
static_assert(sizeof(DisplayConfig) == 24);

enum class InputKind : std::uint16_t {
    PointerAbsolute = 1,
    PointerRelative = 2,
    PointerButton = 3,
    PointerScroll = 4,
    TouchContact = 5,
    Key = 6,
    Text = 7,
};

struct InputEvent {
    InputKind kind;
    std::uint16_t flags;
    std::uint32_t device_id;
    std::uint64_t timestamp_nanos;
    std::int32_t x_fixed;
    std::int32_t y_fixed;
    std::int32_t delta_x_fixed;
    std::int32_t delta_y_fixed;
    std::int32_t value_a;
    std::int32_t value_b;
    std::uint32_t code_point;
    std::uint32_t reserved;
};
static_assert(sizeof(InputEvent) == 48);
static_assert(offsetof(InputEvent, timestamp_nanos) == 8);

}  // namespace deskboxnt::desktop
