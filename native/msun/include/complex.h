// What native/msun's files need of bionic's <complex.h>.
#pragma once
#define _COMPLEX_H
#define complex _Complex
#define _Complex_I ((float _Complex)1.0fi)
#define I _Complex_I
long double complex cacosl(long double complex);
long double complex cacoshl(long double complex);
long double complex casinl(long double complex);
long double complex casinhl(long double complex);
long double complex catanl(long double complex);
long double complex catanhl(long double complex);
long double complex ccosl(long double complex);
long double complex ccoshl(long double complex);
long double complex cexpl(long double complex);
long double complex clogl(long double complex);
long double complex conjl(long double complex);
long double complex cprojl(long double complex);
long double complex csinl(long double complex);
long double complex csinhl(long double complex);
long double complex csqrtl(long double complex);
long double complex ctanl(long double complex);
long double complex ctanhl(long double complex);
long double cabsl(long double complex);
long double cargl(long double complex);
long double cimagl(long double complex);
long double creall(long double complex);
long double complex cpowl(long double complex, long double complex);
double cimag(double complex), creal(double complex);
float cimagf(float complex), crealf(float complex);
