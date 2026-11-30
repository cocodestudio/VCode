package com.cocode.vcode.ide.core.platform.annotations;

import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Marks a member whose visibility is widened purely so unit tests can inspect or reset state.
 */
@Documented
@Retention(RetentionPolicy.CLASS)
public @interface VisibleForTesting {
    int PRIVATE = 2;
    int PACKAGE_PRIVATE = 3;
    int PROTECTED = 4;
    int NONE = 5;

    int otherwise() default PRIVATE;
}
