.class public enum Lfixture/Kind;
.super Ljava/lang/Enum;

.field public static final enum a:Lfixture/Kind;
.field public static final enum b:Lfixture/Kind;

# The constants' names are not their fields': an annotation finds one by what the constructor was given.
.method static constructor <clinit>()V
    .registers 3
    new-instance v0, Lfixture/Kind$First;
    const-string v1, "FIRST"
    const/4 v2, 0x0
    invoke-direct {v0, v1, v2}, Lfixture/Kind$First;-><init>(Ljava/lang/String;I)V
    sput-object v0, Lfixture/Kind;->a:Lfixture/Kind;
    new-instance v0, Lfixture/Kind;
    const-string v1, "SECOND"
    const/4 v2, 0x1
    invoke-direct {v0, v1, v2}, Lfixture/Kind;-><init>(Ljava/lang/String;I)V
    sput-object v0, Lfixture/Kind;->b:Lfixture/Kind;
    return-void
.end method

.method public static values()[Lfixture/Kind;
    .registers 3
    const/4 v0, 0x2
    new-array v0, v0, [Lfixture/Kind;
    const/4 v1, 0x0
    sget-object v2, Lfixture/Kind;->a:Lfixture/Kind;
    aput-object v2, v0, v1
    const/4 v1, 0x1
    sget-object v2, Lfixture/Kind;->b:Lfixture/Kind;
    aput-object v2, v0, v1
    return-object v0
.end method
