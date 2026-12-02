/*
 * Copyright (c) 2025 Donato Corbacio. All rights reserved.
 * Licensed under the terms of the LICENSE file at the repository root.
 */

package com.donatodev.bcm_backend.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a POST (or other non-reading) endpoint the public demo's administrator
 * may still call, because it changes nothing the other visitors see: keeping
 * or ending the session, a search sent as a POST. Everything else that is not
 * a GET is refused to that account by {@link PublicDemoGuard}.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AllowedInReadOnlyDemo {
}
