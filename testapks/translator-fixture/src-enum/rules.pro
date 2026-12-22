# Rename what is not asked for by name, as in a release app; the enums' values() stay, as Android's default rules have it.
-keep class fixture.Checks { public static java.lang.String run(); }
-keep,allowobfuscation @interface fixture.EnumMarks$* { *; }
-keep,allowobfuscation class fixture.Checks$Marked
-keepclassmembers,allowoptimization enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
-keepattributes *Annotation*,InnerClasses,EnclosingMethod
# Without this R8 gives the fields of constants with a class of their own that class's type, and leaves the annotations
# with the fields' old names, which are then nowhere.
-keepclassmembers,allowobfuscation enum fixture.EnumMarks$Rich { <fields>; <init>(...); }
# And without this it drops those classes' constructors, and the enum's static initializer calls the enum's own on them.
-keepclassmembers,allowobfuscation class fixture.EnumMarks$Rich$* { <init>(...); }
