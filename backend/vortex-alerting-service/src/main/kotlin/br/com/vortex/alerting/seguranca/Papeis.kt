package br.com.vortex.alerting.seguranca

import org.springframework.security.access.prepost.PreAuthorize

/**
 * Read access: every role the authorization service issues, as the app's `@CanRead`.
 *
 * On a handler it overrides the class-level [PodeEscrever], which is how the GET endpoints open up to VIEWER.
 * The roles are listed explicitly, with no role hierarchy (ADR 0002, docs/security/roles.md).
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@PreAuthorize("hasAnyRole('VIEWER', 'USER', 'MANAGER', 'ADMIN')")
annotation class PodeLer

/**
 * Write access (define or remove a rule, acknowledge an alert): USER, MANAGER and ADMIN, never VIEWER, as the
 * app's `@CanWrite`. The controllers carry it at class level, so a handler added without an annotation fails
 * closed to write access.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@PreAuthorize("hasAnyRole('USER', 'MANAGER', 'ADMIN')")
annotation class PodeEscrever
