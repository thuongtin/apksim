package java.com.example;

/**
 * A class in a package under java that the platform does not have, as a library's gets when its sources lie one folder
 * too high. ART defines it as any other; HotSpot refuses the name from the app's loader (SecurityException), which ended
 * a large chat app right after its first frame.
 */
public class Misplaced {
  public static String tell() {
    return "misplaced, " + Misplaced.class.getName();
  }
}
