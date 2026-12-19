# Host tests for lib/proto (plain C99, Unity). `make test` is what CI runs.
#   make test         build with -Werror and run all tests
#   make test-asan    same, under AddressSanitizer + UBSan (vendored SHA-256 is exempt from the
#                     shift check: it shifts a promoted byte into the sign bit, harmless with GCC/Clang)
#   make vectors-check  fail if shared/spec/hid-bridge-vectors.json or test/vectors_gen.h is stale
CC      ?= cc
CFLAGS  ?= -std=c99 -O1 -g -Wall -Wextra -Wpedantic -Wshadow -Werror
INC     = -Ilib/proto -Itest -Itest/vendor
SAN     = -fsanitize=address,undefined -fno-sanitize-recover=all
LIB     = $(filter-out lib/proto/vendor/%,$(wildcard lib/proto/*.c))
TESTS   = $(filter-out test/native_check.c,$(wildcard test/*.c))
B       = build

.PHONY: test test-asan vectors-check all clean

all: test

$(B)/plain/%.o: %.c $(wildcard lib/proto/*.h test/*.h) | $(B)
	@mkdir -p $(dir $@)
	$(CC) $(CFLAGS) $(INC) -c $< -o $@
$(B)/plain/vendor.o: lib/proto/vendor/sha256.c
	@mkdir -p $(dir $@)
	$(CC) -std=c99 -O1 -g -w -c $< -o $@
$(B)/plain/unity.o: test/vendor/unity.c
	@mkdir -p $(dir $@)
	$(CC) -std=c99 -O1 -g -w -c $< -o $@
$(B)/asan/%.o: %.c $(wildcard lib/proto/*.h test/*.h) | $(B)
	@mkdir -p $(dir $@)
	$(CC) $(CFLAGS) $(SAN) $(INC) -c $< -o $@
$(B)/asan/vendor.o: lib/proto/vendor/sha256.c
	@mkdir -p $(dir $@)
	$(CC) -std=c99 -O1 -g -w $(SAN) -fno-sanitize=shift -c $< -o $@
$(B)/asan/unity.o: test/vendor/unity.c
	@mkdir -p $(dir $@)
	$(CC) -std=c99 -O1 -g -w $(SAN) -fno-sanitize=shift -c $< -o $@

OBJS_PLAIN = $(patsubst %.c,$(B)/plain/%.o,$(LIB) $(TESTS)) $(B)/plain/vendor.o $(B)/plain/unity.o
OBJS_ASAN  = $(patsubst %.c,$(B)/asan/%.o,$(LIB) $(TESTS)) $(B)/asan/vendor.o $(B)/asan/unity.o

$(B)/test_host: $(OBJS_PLAIN)
	$(CC) $^ -o $@
$(B)/test_host_asan: $(OBJS_ASAN)
	$(CC) $(SAN) $^ -o $@

$(B):
	mkdir -p $(B)

test: $(B)/test_host
	./$(B)/test_host

test-asan: $(B)/test_host_asan
	./$(B)/test_host_asan

vectors-check:
	python3 tools/vectors.py --check

clean:
	rm -rf $(B)
