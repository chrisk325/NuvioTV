// Checks the Dolby Vision Profile 5 colour maths with known colours. It runs on the host; compile it
// with app/src/main/cpp/dovi_p5_lut.cpp and -I app/src/main/cpp.

#include <cmath>
#include <cstdio>

#include "dovi_p5_lut.h"

namespace {

struct Color {
    const char* name;
    // Linear BT.2020, 1.0 = 10000 nits.
    double rgb[3];
};

// Each at about 100 to 500 nits.
constexpr Color kColors[] = {
    {"red", {0.02, 0.0, 0.0}},          {"green", {0.0, 0.02, 0.0}},
    {"blue", {0.0, 0.0, 0.02}},         {"skin", {0.011, 0.0066, 0.0044}},
    {"grey", {0.01, 0.01, 0.01}},       {"white", {0.05, 0.05, 0.05}},
    {"black", {0.0, 0.0, 0.0}},
};

/** Solves m * x = v (Cramer's rule). */
void solve(const double m[9], const double v[3], double x[3]) {
    const auto det = [](const double a[9]) {
        return a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) +
               a[2] * (a[3] * a[7] - a[4] * a[6]);
    };
    const double d = det(m);
    for (int c = 0; c < 3; ++c) {
        double replaced[9];
        for (int i = 0; i < 9; ++i) replaced[i] = i % 3 == c ? v[i / 3] : m[i];
        x[c] = det(replaced) / d;
    }
}

/** What an encoder does: linear BT.2020 -> IPT-PQ-c2, with the RPU's usual Profile 5 matrices. */
void encode(const dovi_p5::Params& params, const double rgb[3], double ipt[3]) {
    // BT.2020 -> LMS as published (fixed point /16384); not taken from the code under test.
    constexpr double kRgbToLms[9] = {7222, 8771, 390, 2654, 12430, 1300, 0, 422, 15962};
    double lms[3];
    for (int r = 0; r < 3; ++r) {
        lms[r] = 0.0;
        for (int c = 0; c < 3; ++c) lms[r] += kRgbToLms[r * 3 + c] / 16384.0 * rgb[c];
    }
    double mixed[3];
    solve(params.lmsCrosstalk, lms, mixed);
    double pq[3];
    for (int c = 0; c < 3; ++c) pq[c] = dovi_p5::pqOetf(mixed[c]);
    solve(params.nonlinear, pq, ipt);
    for (int c = 0; c < 3; ++c) ipt[c] += params.nonlinearOffset[c];
}

}  // namespace

int main() {
    const dovi_p5::Params params;  // No reshaping: the base layer is the IPT itself.
    int failures = 0;
    for (const Color& color : kColors) {
        double ipt[3];
        encode(params, color.rgb, ipt);
        double pq[3];
        dovi_p5::mapPixel(params, ipt, pq);
        double got[3];
        bool ok = true;
        for (int c = 0; c < 3; ++c) {
            got[c] = dovi_p5::pqEotf(pq[c]);
            // Half a percent of a primary: the published matrix is rounded.
            ok = ok && std::fabs(got[c] - color.rgb[c]) < 0.0001;
        }
        std::printf("%-6s expected %.4f %.4f %.4f  got %.4f %.4f %.4f  %s\n", color.name, color.rgb[0],
                    color.rgb[1], color.rgb[2], got[0], got[1], got[2], ok ? "ok" : "FAILED");
        if (!ok) ++failures;
    }
    return failures == 0 ? 0 : 1;
}
