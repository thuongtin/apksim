package dev.apksim.composeapp

/**
 * testapks/loader-fixture/inotifyfixture.c (libinotifyfixture.so): Linux's inotify, which dart:io's Directory.watch and
 * other file watchers are made of. Each check takes an empty folder and returns "ok" or what went wrong. InotifyTest
 * calls them.
 */
object InotifyFixture {
  init {
    System.loadLibrary("inotifyfixture")
  }

  /** [name]: "files", "watches" or another of the source's `checks`. */
  external fun check(name: String, dir: String): String

  /** The calling thread, for [interrupt]. */
  external fun thread(): Long

  /**
   * Interrupts what [thread] waits in with a few of [signal] (EINTR), for a handler of the fixture's own, or with [jvms]
   * for the one the JVM has for it. How many were handled, or with [jvms] sent.
   */
  external fun interrupt(thread: Long, signal: Int, jvms: Boolean): Int
}
