# Regenerate from translator-fixture with:
# smali assemble try-range -o try-range.dex
.class public final Lfixture/Checks;
.super Ljava/lang/Object;

# D8's layout of a synchronized block in a large method: another path's const-wide sits inside the lock's catch-all
# range, where v0 is that path's long and not the lock the handler releases. It cannot throw, so ART never takes v0
# from there to the handler. A JVM whose exception table covers it does: v0 is then a long and a reference at once,
# and a garbage collection with this frame on the stack stops the process.
.method static locked(Ljava/lang/Object;Z)J
    .registers 8

    const-wide/16 v0, 0x5
    if-eqz p1, :other

    move-object v0, p0
    monitor-enter v0
    :try_start
    invoke-static {}, Ljava/lang/System;->gc()V
    goto :unlock

    :other
    const-wide/16 v2, 0x0
    :try_end
    .catchall {:try_start .. :try_end} :failed
    add-long/2addr v0, v2
    return-wide v0

    :unlock
    monitor-exit v0
    const-wide/16 v0, 0x7
    return-wide v0

    :failed
    move-exception v4
    monitor-exit v0
    throw v4
.end method

# The same, where v0 has no value on the other path. The handler must still run for the call before that path's code.
.method static caught(Ljava/lang/String;)I
    .registers 5

    if-eqz p0, :none
    const/16 v0, 0x9
    :try_start
    invoke-static {p0}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I
    move-result v1
    goto :parsed

    :none
    const-wide/16 v2, 0x0
    :try_end
    .catch Ljava/lang/NumberFormatException; {:try_start .. :try_end} :bad
    long-to-int v1, v2

    :parsed
    return v1

    :bad
    move-exception v1
    return v0
.end method

.method public static run()Ljava/lang/String;
    .registers 5

    const-class v0, Lfixture/Checks;
    const/4 v1, 0x0
    invoke-static {v0, v1}, Lfixture/Checks;->locked(Ljava/lang/Object;Z)J
    move-result-wide v1
    const-wide/16 v3, 0x5
    cmp-long v1, v1, v3
    if-nez v1, :wrong_other

    const/4 v1, 0x1
    invoke-static {v0, v1}, Lfixture/Checks;->locked(Ljava/lang/Object;Z)J
    move-result-wide v1
    const-wide/16 v3, 0x7
    cmp-long v1, v1, v3
    if-nez v1, :wrong_locked

    invoke-static {v0}, Ljava/lang/Thread;->holdsLock(Ljava/lang/Object;)Z
    move-result v1
    if-nez v1, :wrong_unlock

    const-string v0, "not a number"
    invoke-static {v0}, Lfixture/Checks;->caught(Ljava/lang/String;)I
    move-result v0
    const/16 v1, 0x9
    if-ne v0, v1, :wrong_caught

    const/4 v0, 0x0
    invoke-static {v0}, Lfixture/Checks;->caught(Ljava/lang/String;)I
    move-result v0
    if-nez v0, :wrong_caught

    const-string v0, ""
    return-object v0

    :wrong_other
    const-string v0, "the path beside the lock lost its long\n"
    return-object v0

    :wrong_locked
    const-string v0, "the locked path returned the wrong value\n"
    return-object v0

    :wrong_unlock
    const-string v0, "the lock was not released\n"
    return-object v0

    :wrong_caught
    const-string v0, "the handler did not get the value from before the call\n"
    return-object v0
.end method
