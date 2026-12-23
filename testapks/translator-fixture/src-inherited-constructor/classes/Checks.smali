# Regenerate from translator-fixture with:
# smali assemble src-inherited-constructor/classes -o inherited-constructor/classes.dex
# smali assemble src-inherited-constructor/classes2 -o inherited-constructor/classes2.dex
#
# new and super() of classes that only inherit the constructor named (a large messaging app has 19,000). ART looks for it in
# the superclasses; the JVM only in the class named.
.class public final Lfixture/Checks;
.super Ljava/lang/Object;

.annotation runtime Lfixture/Mark;
    first = .enum Lfixture/Kind;->a:Lfixture/Kind;
    second = .enum Lfixture/Kind;->b:Lfixture/Kind;
.end annotation

.method public static run()Ljava/lang/String;
    .registers 5
    const-string v0, ""

    :start_0
    invoke-static {}, Lfixture/Checks;->near()Ljava/lang/String;
    move-result-object v1
    :end_0
    .catch Ljava/lang/Throwable; {:start_0 .. :end_0} :failed_0
    :check_0
    const-string v2, "near"
    const-string v3, "none"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_1
    invoke-static {}, Lfixture/Checks;->nearArguments()Ljava/lang/String;
    move-result-object v1
    :end_1
    .catch Ljava/lang/Throwable; {:start_1 .. :end_1} :failed_1
    :check_1
    const-string v2, "nearArguments"
    const-string v3, "near"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_2
    invoke-static {}, Lfixture/Checks;->farRange()Ljava/lang/String;
    move-result-object v1
    :end_2
    .catch Ljava/lang/Throwable; {:start_2 .. :end_2} :failed_2
    :check_2
    const-string v2, "farRange"
    const-string v3, "far"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_3
    invoke-static {}, Lfixture/Checks;->nearOfFar()Ljava/lang/String;
    move-result-object v1
    :end_3
    .catch Ljava/lang/Throwable; {:start_3 .. :end_3} :failed_3
    :check_3
    const-string v2, "nearOfFar"
    const-string v3, "both"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_4
    invoke-static {}, Lfixture/Checks;->superCall()Ljava/lang/String;
    move-result-object v1
    :end_4
    .catch Ljava/lang/Throwable; {:start_4 .. :end_4} :failed_4
    :check_4
    const-string v2, "superCall"
    const-string v3, "sub"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_5
    invoke-static {}, Lfixture/Checks;->object()Ljava/lang/String;
    move-result-object v1
    :end_5
    .catch Ljava/lang/Throwable; {:start_5 .. :end_5} :failed_5
    :check_5
    const-string v2, "object"
    const-string v3, "fixture.OfObject"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_6
    invoke-static {}, Lfixture/Checks;->framework()Ljava/lang/String;
    move-result-object v1
    :end_6
    .catch Ljava/lang/Throwable; {:start_6 .. :end_6} :failed_6
    :check_6
    const-string v2, "framework"
    const-string v3, "fixture.OfList"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_7
    invoke-static {}, Lfixture/Checks;->nowhere()Ljava/lang/String;
    move-result-object v1
    :end_7
    .catch Ljava/lang/Throwable; {:start_7 .. :end_7} :failed_7
    :check_7
    const-string v2, "nowhere"
    const-string v3, "true"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_8
    invoke-static {}, Lfixture/Checks;->firstConstant()Ljava/lang/String;
    move-result-object v1
    :end_8
    .catch Ljava/lang/Throwable; {:start_8 .. :end_8} :failed_8
    :check_8
    const-string v2, "firstConstant"
    const-string v3, "FIRST"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0

    :start_9
    invoke-static {}, Lfixture/Checks;->secondConstant()Ljava/lang/String;
    move-result-object v1
    :end_9
    .catch Ljava/lang/Throwable; {:start_9 .. :end_9} :failed_9
    :check_9
    const-string v2, "secondConstant"
    const-string v3, "SECOND"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0
    :start_10
    invoke-static {}, Lfixture/Checks;->platformStub()Ljava/lang/String;
    move-result-object v1
    :end_10
    .catch Ljava/lang/Throwable; {:start_10 .. :end_10} :failed_10
    :check_10
    const-string v2, "platformStub"
    const-string v3, "1"
    invoke-static {v0, v2, v1, v3}, Lfixture/Checks;->check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    move-result-object v0
    return-object v0

    :failed_0
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_0

    :failed_1
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_1

    :failed_2
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_2

    :failed_3
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_3

    :failed_4
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_4

    :failed_5
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_5

    :failed_6
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_6

    :failed_7
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_7

    :failed_8
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_8

    :failed_9
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_9

    :failed_10
    move-exception v1
    invoke-virtual {v1}, Ljava/lang/Throwable;->toString()Ljava/lang/String;
    move-result-object v1
    goto/16 :check_10
.end method

.method private static check(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;
    .registers 6
    invoke-virtual {p3, p2}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z
    move-result v0
    if-nez v0, :same
    new-instance v0, Ljava/lang/StringBuilder;
    invoke-direct {v0, p0}, Ljava/lang/StringBuilder;-><init>(Ljava/lang/String;)V
    invoke-virtual {v0, p1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    const-string v1, ": "
    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    invoke-virtual {v0, p2}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    const-string v1, "\n"
    invoke-virtual {v0, v1}, Ljava/lang/StringBuilder;->append(Ljava/lang/String;)Ljava/lang/StringBuilder;
    invoke-virtual {v0}, Ljava/lang/StringBuilder;->toString()Ljava/lang/String;
    move-result-object p0
    :same
    return-object p0
.end method

.method private static near()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/Near;
    invoke-direct {v0}, Lfixture/Near;-><init>()V
    iget-object v0, v0, Lfixture/Near;->text:Ljava/lang/String;
    return-object v0
.end method

.method private static nearArguments()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/Near;
    const-string v1, "near"
    const-wide/16 v2, 0x1
    invoke-direct {v0, v1, v2, v3}, Lfixture/Near;-><init>(Ljava/lang/String;J)V
    iget-object v0, v0, Lfixture/Near;->text:Ljava/lang/String;
    return-object v0
.end method

.method private static farRange()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/Far;
    const-string v1, "far"
    const-wide/16 v2, 0x1
    invoke-direct/range {v0 .. v3}, Lfixture/Far;-><init>(Ljava/lang/String;J)V
    iget-object v0, v0, Lfixture/Far;->text:Ljava/lang/String;
    return-object v0
.end method

.method private static nearOfFar()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/NearOfFar;
    const-string v1, "both"
    const-wide/16 v2, 0x1
    invoke-direct {v0, v1, v2, v3}, Lfixture/NearOfFar;-><init>(Ljava/lang/String;J)V
    iget-object v0, v0, Lfixture/NearOfFar;->text:Ljava/lang/String;
    return-object v0
.end method

.method private static superCall()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/Sub;
    const-string v1, "sub"
    invoke-direct {v0, v1}, Lfixture/Sub;-><init>(Ljava/lang/String;)V
    iget-object v0, v0, Lfixture/Sub;->text:Ljava/lang/String;
    return-object v0
.end method

.method private static object()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/OfObject;
    invoke-direct {v0}, Lfixture/OfObject;-><init>()V
    invoke-virtual {v0}, Ljava/lang/Object;->getClass()Ljava/lang/Class;
    move-result-object v0
    invoke-virtual {v0}, Ljava/lang/Class;->getName()Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method

.method private static framework()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/OfList;
    const/16 v1, 0x20
    invoke-direct {v0, v1}, Lfixture/OfList;-><init>(I)V
    invoke-virtual {v0}, Ljava/lang/Object;->getClass()Ljava/lang/Class;
    move-result-object v0
    invoke-virtual {v0}, Ljava/lang/Class;->getName()Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method

.method private static platformStub()Ljava/lang/String;
    .registers 4
    new-instance v0, Lfixture/OfStub;
    invoke-direct {v0}, Lfixture/OfStub;-><init>()V
    const-string v1, "a"
    invoke-virtual {v0, v1}, Ljava/util/ArrayDeque;->add(Ljava/lang/Object;)Z
    invoke-virtual {v0}, Ljava/util/ArrayDeque;->size()I
    move-result v0
    invoke-static {v0}, Ljava/lang/String;->valueOf(I)Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method

.method private static nowhere()Ljava/lang/String;
    .registers 4
    :start
    new-instance v0, Lfixture/OfObject;
    const/4 v1, 0x1
    invoke-direct {v0, v1}, Lfixture/OfObject;-><init>(I)V
    :end
    .catch Ljava/lang/NoSuchMethodError; {:start .. :end} :missing
    const-string v0, "made"
    return-object v0
    :missing
    move-exception v0
    invoke-virtual {v0}, Ljava/lang/Throwable;->getMessage()Ljava/lang/String;
    move-result-object v0
    const-string v1, "OfObject"
    invoke-virtual {v0, v1}, Ljava/lang/String;->contains(Ljava/lang/CharSequence;)Z
    move-result v0
    invoke-static {v0}, Ljava/lang/String;->valueOf(Z)Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method

.method private static firstConstant()Ljava/lang/String;
    .registers 4
    const-class v0, Lfixture/Checks;
    const-class v1, Lfixture/Mark;
    invoke-virtual {v0, v1}, Ljava/lang/Class;->getAnnotation(Ljava/lang/Class;)Ljava/lang/annotation/Annotation;
    move-result-object v0
    check-cast v0, Lfixture/Mark;
    invoke-interface {v0}, Lfixture/Mark;->first()Lfixture/Kind;
    move-result-object v0
    invoke-virtual {v0}, Ljava/lang/Enum;->name()Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method

.method private static secondConstant()Ljava/lang/String;
    .registers 4
    const-class v0, Lfixture/Checks;
    const-class v1, Lfixture/Mark;
    invoke-virtual {v0, v1}, Ljava/lang/Class;->getAnnotation(Ljava/lang/Class;)Ljava/lang/annotation/Annotation;
    move-result-object v0
    check-cast v0, Lfixture/Mark;
    invoke-interface {v0}, Lfixture/Mark;->second()Lfixture/Kind;
    move-result-object v0
    invoke-virtual {v0}, Ljava/lang/Enum;->name()Ljava/lang/String;
    move-result-object v0
    return-object v0
.end method
