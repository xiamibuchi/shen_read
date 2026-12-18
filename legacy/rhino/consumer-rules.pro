# ══════════════════════════════════════════════════════════════
# Rhino / htmlunit-core-js 的 R8 规则
# ══════════════════════════════════════════════════════════════
#
# 为什么必须保留：
# 书源 JS 通过反射访问 Java 类（`java.*` 绑定 + NativeJavaObject），
# 引擎内部也大量反射。R8 不知道这些引用关系，会裁掉或重命名相关类，
# 结果是 **debug 正常、release 崩** —— 最典型的 R8 事故形态。
#
# 这里沿用旧项目 modules/rhino/consumer-rules.pro 的规则；
# 排除 ast/xml/commonjs/optimizer/serialize/tools 是为了瘦身
# （这些子包在运行时用不到），别误删。
#
# 改动此文件后必须跑 `assembleRelease` 并实测 JS 书源。

# hide the original source file name.
#-renamesourcefileattribute SourceFile

## HtmlUnit core-js (Rhino fork)
-keep class
!org.htmlunit.corejs.javascript.ast.**,
!org.htmlunit.corejs.javascript.xml.**,
!org.htmlunit.corejs.javascript.commonjs.**,
!org.htmlunit.corejs.javascript.optimizer.**,
!org.htmlunit.corejs.javascript.serialize.**,
!org.htmlunit.corejs.javascript.tools.**,
org.htmlunit.corejs.javascript.** { *; }

-dontwarn org.htmlunit.corejs.javascript.engine.RhinoScriptEngineFactory
### 以下内容是更新rhino1.7.14.jar后IDE提示添加的
-dontwarn java.beans.**
-dontwarn javax.script.**
### 以下内容是更新rhino1.8.0.jar后IDE提示添加的
-dontwarn jdk.dynalink.CallSiteDescriptor
-dontwarn jdk.dynalink.DynamicLinker
-dontwarn jdk.dynalink.DynamicLinkerFactory
-dontwarn jdk.dynalink.NamedOperation
-dontwarn jdk.dynalink.Namespace
-dontwarn jdk.dynalink.NamespaceOperation
-dontwarn jdk.dynalink.Operation
-dontwarn jdk.dynalink.RelinkableCallSite
-dontwarn jdk.dynalink.StandardNamespace
-dontwarn jdk.dynalink.StandardOperation
-dontwarn jdk.dynalink.linker.GuardedInvocation
-dontwarn jdk.dynalink.linker.GuardingDynamicLinker
-dontwarn jdk.dynalink.linker.LinkRequest
-dontwarn jdk.dynalink.linker.LinkerServices
-dontwarn jdk.dynalink.linker.TypeBasedGuardingDynamicLinker
-dontwarn jdk.dynalink.linker.support.CompositeTypeBasedGuardingDynamicLinker
-dontwarn jdk.dynalink.linker.support.Guards
-dontwarn jdk.dynalink.support.ChainedCallSite
