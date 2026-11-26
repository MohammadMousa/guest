package com.guest.auth;

import java.lang.annotation.*;

/** Callable only by a signed-in user whose role has this permission. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Requires {
    Permission value();
}
