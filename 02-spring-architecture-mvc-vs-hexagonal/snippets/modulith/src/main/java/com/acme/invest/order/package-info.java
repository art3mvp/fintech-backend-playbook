/**
 * Order module of a MODULAR MONOLITH variant of Acme Invest (order + portfolio + pricing in one
 * deployable). With Spring Modulith, each direct sub-package of the application's main package
 * (com.acme.invest.order, com.acme.invest.portfolio, ...) is an application module; its
 * top-level package is the module API, sub-packages are internal by default.
 *
 * allowedDependencies makes the intended graph explicit; verify() fails on anything else.
 * (With Boot 3.5 use Spring Modulith 1.4.x; Spring Modulith 2.x targets Boot 4. Check the docs.)
 */
@org.springframework.modulith.ApplicationModule(allowedDependencies = {"pricing"})
package com.acme.invest.order;
