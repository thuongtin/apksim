package fixture;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Read at run time. build.sh compiles the uses against this file, then the file again without the lines that say so. */
@Retention(RetentionPolicy.RUNTIME)
@interface Storage {
  String key();

  boolean shared() default false;
}
