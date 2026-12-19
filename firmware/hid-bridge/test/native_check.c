/* Only for `pio run -e native`: lets PlatformIO link lib/proto with the host toolchain as a compile check.
 * The real tests are test/test_*.c, run by `make test`. */
#include "glue.h"

int main(void)
{
    proto_t p;
    proto_init(&p, PROTO_PROFILE_COMPOSITE, false);
    return (int)proto_state(&p);
}
