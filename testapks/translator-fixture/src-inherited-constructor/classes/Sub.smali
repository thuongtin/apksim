.class public Lfixture/Sub;
.super Lfixture/NearOfFar;

.method public constructor <init>(Ljava/lang/String;)V
    .registers 4
    const-wide/16 v0, 0x1
    # super(text, 1), three classes above the one it names.
    invoke-direct {p0, p1, v0, v1}, Lfixture/NearOfFar;-><init>(Ljava/lang/String;J)V
    return-void
.end method
