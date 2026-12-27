# 专题 14（L3）：字节码阅读与 javap 导读

> 代码在 `src/main/java/lab/level3/bytecode/`，测试在 `BytecodeAndGcTest`。
> 前置：L1 专题 7（类加载）、专题 3（动态代理）。
> 本篇结构：原理 → 代码导读 → 面试问答 5 题 → 练习 4 题。

## 一、原理

### 1.1 class 文件结构（JVMS §4）

```
u4 magic              0xCAFEBABE 魔数（文件类型标识，与扩展名无关）
u2 minor / u2 major   版本：52=Java8, 55=11, 61=17, 65=21
u2 cp_count + cp[]    常量池：字面量 + 符号引用，索引从 1 起
u2 access_flags       public/final/interface 位标志
u2 this / u2 super    指向常量池 Class 条目
interfaces[] / fields[] / methods[]（含 Code 属性=指令序列）/ attributes[]
```

常量池条目类型：Utf8、Integer/Long（占两槽！）、String、Class、
Fieldref/Methodref（类+名字类型）、NameAndType、InvokeDynamic 等。
理解常量池的**符号引用**，就理解类加载"解析"阶段（符号引用→直接引用）、
动态链接、以及改方法签名为何要重编调用方（二进制兼容性）。

### 1.2 javap 导读

```bash
javap -v -p -cp target/classes 'lab.level3.bytecode.ClassFileReader$DemoDish'
```

- 头部：major version、flags、this/super——与本仓库解析器输出对照；
- Constant pool：`#7 = Methodref #8.#9` 这种引用链，`//` 后是注释展开；
- 方法区 Code：指令序列。必看四组：
  - `i++` = iload/iadd/istore 三条指令 → 非原子，并发丢更新的根源；
  - 字符串拼接（JDK9+）= invokedynamic StringConcatFactory，不是 StringBuilder；
  - try-finally = finally 代码块复制多份（不是跳转）；
  - synchronized 方法 = ACC_SYNCHRONIZED 标志，同步块 = monitorenter/monitorexit。
- LineNumberTable/LocalVariableTable 是调试属性，生产可关（-g:none）减小体积。

### 1.3 运行时生成字节码：动态代理与 Lambda

JDK 动态代理：ProxyGenerator 运行时拼出 $Proxy0 类字节码
（实现目标接口、每方法转调 InvocationHandler.invoke），defineClass 进内存。
加 `-Djdk.proxy.ProxyGenerator.saveGeneratedFiles=true` 可 dump 出来 javap。
CGLIB/ASM 是直接拼字节数组生成子类，所以不能代理 final 类/方法。
Lambda 不生成 .class 文件：invokedynamic 指令 + LambdaMetafactory
在首次执行时运行时生成实现类，之后缓存——这也是 invokedynamic 的存在理由：
把"怎么链接"推迟到运行时，JVM 语言（Scala/Kotlin/Groovy）都靠它。

## 二、代码导读

- `ClassFileReader.parse`：魔数校验、版本、常量池全条目解析（含 Long 双槽跳过）、
  this/super 类名解析；与 javap -v 输出对照看。
- `compileAndParse`：运行时用 JavaCompiler 编译源码再解析——
  "生成字节码"的最小演示，框架拼字节数组产出的也是这套格式。
- 单测：解析自己的 DemoDish、运行时编译含 Long 常量的类、魔数错误拒绝。

## 三、面试问答 5 题

1. **class 文件结构？魔数和版本号？** 见 1.1；0xCAFEBABE，61=Java17，
   高版本 class 在低版本 JVM 跑报 UnsupportedClassVersionError。
2. **常量池存什么？符号引用何时变直接引用？** 字面量+符号引用；
   类加载解析阶段（或首次使用时惰性解析）。
3. **i++ 为什么线程不安全？** 字节码三条指令，读-改-写非原子。
4. **JDK 动态代理的字节码怎么来？** 运行时生成 $Proxy0 并 defineClass；
   CGLIB 用 ASM 生成子类，不能代理 final。
5. **Lambda 与匿名内部类区别？** Lambda 是 invokedynamic 运行时生成，
   不产生 .class 文件、无 this 引用差异、性能更好。

## 四、练习 4 题

1. javap 看一个 synchronized 块与 try-finally，逐行标注指令含义。
2. dump 出 JDK 代理生成的 $Proxy0 并 javap，指出 invoke 转调位置。
3. 给解析器加 method_info 解析：列出方法名与描述符。
4. 写两个版本字符串拼接（+ 与 StringBuilder），javap 对比 invokedynamic。
