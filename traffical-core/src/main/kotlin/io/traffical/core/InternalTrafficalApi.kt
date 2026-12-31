package io.traffical.core

/**
 * Marks declarations that are public only so the SDK's own modules can share them.
 *
 * They are not part of the supported API and can change or disappear in any release.
 */
@RequiresOptIn(
    message = "This is internal to the Traffical SDK and can change without notice.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.TYPEALIAS,
)
public annotation class InternalTrafficalApi
