// 自动生成：直播 H5E stride 分类器（wasm oracle 拟合）
// 用法：在 cctv_h5e_decrypt.hpp 的 namespace cctv_h5e 内 include 本文件。
// 注意：这是经验拟合模型，仅覆盖当前观测到的直播头字节族。

inline uint32_t live_type1_stride(const uint8_t* nal) {
  const int b0 = nal[0];
  const int b1 = nal[1];
  const int b2 = nal[2];
  const int b3 = nal[3];
  const int b4 = nal[4];
  const int b5 = nal[5];
  const int b6 = nal[6];
  const int b7 = nal[7];
  // decision-tree stride classifier fitted from wasm oracle
    if (b3 <= 8.5) {
      return 198;
    } else {
      if (b2 <= 94.0) {
        if (b5 <= 247.0) {
          if (b2 <= 36.0) {
            if (b6 <= 246.5) {
              if (b7 <= 18.5) {
                if (b4 <= 75.5) {
                  return 207;
                } else {
                  if (b5 <= 111.0) {
                    return 142;
                  } else {
                    return 224;
                  }
                }
              } else {
                return 224;
              }
            } else {
              if (b2 <= 20.5) {
                return 141;
              } else {
                if (b5 <= 63.0) {
                  return 205;
                } else {
                  return 206;
                }
              }
            }
          } else {
            if (b4 <= 134.0) {
              if (b3 <= 217.5) {
                return 224;
              } else {
                return 168;
              }
            } else {
              return 224;
            }
          }
        } else {
          return 136;
        }
      } else {
        if (b3 <= 187.5) {
          if (b0 <= 33.0) {
            if (b3 <= 140.0) {
              if (b3 <= 76.0) {
                return 140;
              } else {
                return 224;
              }
            } else {
              return 140;
            }
          } else {
            if (b3 <= 106.0) {
              return 224;
            } else {
              if (b7 <= 109.0) {
                return 224;
              } else {
                return 168;
              }
            }
          }
        } else {
          if (b0 <= 33.0) {
            if (b6 <= 15.5) {
              return 200;
            } else {
              return 168;
            }
          } else {
            return 171;
          }
        }
      }
    }
}

inline uint32_t live_type5_stride(const uint8_t* nal) {
  const int k0 = nal[5];
  const int k1 = nal[6];
  const int k2 = nal[7];
  const int k3 = nal[8];
  const int k4 = nal[9];
  const int k5 = nal[10];
  const int k6 = nal[11];
  const int k7 = nal[12];
  const int k8 = nal[13];
  const int k9 = nal[14];
  const int k10 = nal[15];
  const int k11 = nal[16];
  const int k12 = nal[17];
  const int k13 = nal[18];
  const int k14 = nal[19];
  const int k15 = nal[20];
  // decision-tree stride classifier fitted from wasm oracle
    if (k3 <= 138.0) {
      if (k0 <= 254.5) {
        if (k6 <= 74.0) {
          return 224;
        } else {
          if (k14 <= 133.5) {
            return 116;
          } else {
            return 170;
          }
        }
      } else {
        return 256;
      }
    } else {
      if (k10 <= 24.5) {
        return 219;
      } else {
        if (k8 <= 7.0) {
          return 242;
        } else {
          if (k11 <= 21.5) {
            return 224;
          } else {
            if (k5 <= 27.0) {
              return 165;
            } else {
              if (k8 <= 24.0) {
                return 159;
              } else {
                return 160;
              }
            }
          }
        }
      }
    }
}
