.class public Lfixture/NearBase;
.super Ljava/lang/Object;

.field public final text:Ljava/lang/String;

.method public constructor <init>()V
    .registers 2
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    const-string v0, "none"
    iput-object v0, p0, Lfixture/NearBase;->text:Ljava/lang/String;
    return-void
.end method

.method public constructor <init>(Ljava/lang/String;J)V
    .registers 4
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    iput-object p1, p0, Lfixture/NearBase;->text:Ljava/lang/String;
    return-void
.end method
