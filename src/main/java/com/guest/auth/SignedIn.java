package com.guest.auth;

import java.lang.annotation.*;

/** Callable by any signed-in user, whatever the role. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface SignedIn {}
