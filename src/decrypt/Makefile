CXX ?= g++
CXXFLAGS ?= -std=c++17 -O2

TARGET := live_decrypt_cli
SRC := live_decrypt_cli.cpp

.PHONY: all clean test

all: $(TARGET)

$(TARGET): $(SRC) cctv_h5e_decrypt_live.hpp live_stride_generated.inc
	$(CXX) $(CXXFLAGS) -o $@ $(SRC)

test: $(TARGET)
	./$(TARGET) ../../samples/encrypted/seg0.ts /tmp/cctv_decrypted_test.ts

clean:
	rm -f $(TARGET)
