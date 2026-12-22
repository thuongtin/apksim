package fixture;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** The enums and the annotation of Checks's shape. R8 renames the constants' fields to a, b, c... and keeps their names. */
public final class EnumMarks {
  private EnumMarks() {}

  /** Two constants whose names are the other's new field name: looked up by the field's name, each finds the wrong one. */
  public enum Swapped { b, a }

  public enum Plain { FIRST, SECOND, THIRD }

  /** Constants with a class of their own, more constructor arguments and an argument that is a String too. */
  public enum Rich {
    LONG_ARGUMENT(7L, "not the name") {
      @Override
      String show() {
        return "one";
      }
    },
    NULL_ARGUMENT(1L << 40, null) {
      @Override
      String show() {
        return "two";
      }
    };

    final long number;
    final String text;

    Rich(long number, String text) {
      this.number = number;
      this.text = text;
    }

    abstract String show();
  }

  @Retention(RetentionPolicy.RUNTIME)
  public @interface Inner {
    Plain value();
  }

  @Retention(RetentionPolicy.RUNTIME)
  public @interface Mark {
    Plain one();

    Swapped[] swapped();

    Rich[] rich();

    Inner nested();

    Plain unset() default Plain.THIRD;

    /** The platform's enum: its fields have its constants' names. */
    RetentionPolicy platform();
  }
}
