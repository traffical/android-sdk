package io.traffical.core.internal

import io.traffical.core.InternalTrafficalApi

/**
 * Whether an error can be caught and the app can go on as if nothing had happened.
 *
 * That holds for all exceptions, and for most errors as well: an app's `toString` with a `TODO()`
 * in it, a class that an old device does not have, a stack that one call used up. It does not hold
 * for a lack of memory, which concerns the whole process.
 */
@InternalTrafficalApi
public fun isContainable(error: Throwable): Boolean = error !is VirtualMachineError || error is StackOverflowError
