package lab.springmini;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;

import lab.springmini.annotation.Autowired;
import lab.springmini.annotation.Component;
import lab.springmini.annotation.Order;
import lab.springmini.aop.AopProxyFactory;
import lab.springmini.aop.AspectAdvice;
import lab.springmini.aop.ProceedingJoinPoint;
import lab.springmini.tx.TxManager;

/**
 * 迷你 IoC 容器，复刻 Spring ApplicationContext 的核心骨架：
 * 包扫描注册 BeanDefinition -&gt; 实例化 -&gt; 依赖注入 -&gt; AOP 代理 -&gt; 单例池。
 * <p>
 * <b>三级缓存</b>（解决字段注入的循环依赖，和 Spring 同名同义）：
 * <ul>
 *   <li>一级 singletonObjects：完全创建好的单例，日常 getBean 走这里；</li>
 *   <li>二级 earlySingletonObjects：已提前暴露、但还没填充完属性的早期引用；</li>
 *   <li>三级 singletonFactories：生产早期引用的工厂，延迟到真正有人需要时才调用。</li>
 * </ul>
 * 为什么需要三级而不是两级：如果 Bean 需要 AOP 代理，提前暴露出去的必须是
 * <b>代理对象</b>而不是原始对象，否则循环依赖的另一方拿到的是没织入切面的裸对象，
 * 而且和最终单例不是同一个对象。用工厂延迟生产，就是为了在「确实发生循环依赖」
 * 时才决定要不要提前创建代理；没有循环依赖时，代理在初始化阶段正常创建即可。
 * <p>
 * 构造器循环依赖则无解：对象都还没造出来，没有任何引用可以提前暴露，
 * 只能抛 {@link BeanCurrentlyInCreationException}——Spring 也是如此。
 */
public class MiniApplicationContext implements AutoCloseable {

    /** 构造器循环依赖时抛出，消息里带完整依赖链方便定位。 */
    public static class BeanCurrentlyInCreationException extends RuntimeException {
        public BeanCurrentlyInCreationException(String message) {
            super(message);
        }
    }

    /** 按类型/名称找不到 Bean（或候选不唯一）时抛出。 */
    public static class NoSuchBeanException extends RuntimeException {
        public NoSuchBeanException(String message) {
            super(message);
        }
    }

    /** Bean 定义：只有名字和类型。真实 Spring 的 BeanDefinition 还带作用域、懒加载等一堆属性。 */
    private record BeanDefinition(String name, Class<?> type) {
    }

    private final Map<String, BeanDefinition> definitions = new LinkedHashMap<>();

    // ---- 三级缓存 ----
    private final Map<String, Object> singletonObjects = new ConcurrentHashMap<>();
    private final Map<String, Object> earlySingletonObjects = new ConcurrentHashMap<>();
    private final Map<String, Supplier<Object>> singletonFactories = new ConcurrentHashMap<>();

    /** 已提前创建的 AOP 代理，保证循环依赖方拿到的和最终单例是同一个对象。 */
    private final Map<String, Object> earlyProxyCache = new ConcurrentHashMap<>();
    /** 正在执行构造器的 Bean 集合：此时还没有对象可暴露，再被依赖就是构造器循环。 */
    private final Deque<String> creationStack = new ArrayDeque<>();
    private final List<String> constructorCreating = new ArrayList<>();

    private final TxManager txManager = new TxManager();
    private AopProxyFactory proxyFactory;
    private boolean refreshed;

    public MiniApplicationContext() {
        // 事务管理器作为现成单例注册进去，这样 Bean 也能 @Autowired 它
        singletonObjects.put("txManager", txManager);
    }

    /** 显式注册一批组件类并立即刷新（测试和小例子用这个最直接）。 */
    public MiniApplicationContext(Class<?>... componentClasses) {
        this();
        register(componentClasses);
        refresh();
    }

    /** 包扫描入口：扫描指定包（含子包）下所有 @Component 并刷新容器。 */
    public static MiniApplicationContext scanPackage(String basePackage) {
        MiniApplicationContext ctx = new MiniApplicationContext();
        ctx.scan(basePackage);
        ctx.refresh();
        return ctx;
    }

    /** 注册组件类（不要求带 @Component，显式注册即视为组件）。 */
    public MiniApplicationContext register(Class<?>... componentClasses) {
        for (Class<?> clazz : componentClasses) {
            String name = beanNameOf(clazz);
            definitions.put(name, new BeanDefinition(name, clazz));
        }
        return this;
    }

    /**
     * 包扫描：把包名换成路径，用类加载器找到 classpath 上的目录，
     * 遍历 .class 文件、加载类、挑出带 @Component 的注册。
     * 这就是 Spring @ComponentScan 背后做的事（它还要处理 jar 包和 ASM 元数据读取，
     * 这里只演示文件系统目录这一条主线）。
     */
    public MiniApplicationContext scan(String basePackage) {
        String path = basePackage.replace('.', '/');
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        try {
            Enumeration<URL> resources = cl.getResources(path);
            boolean found = false;
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                if (!"file".equals(url.getProtocol())) {
                    continue; // jar 包扫描需遍历 JarFile，这里从略
                }
                found = true;
                Path root = Path.of(url.toURI());
                try (Stream<Path> walk = Files.walk(root)) {
                    walk.filter(p -> p.toString().endsWith(".class"))
                            .filter(p -> !p.getFileName().toString().contains("$"))
                            .forEach(p -> {
                                String relative = root.relativize(p).toString()
                                        .replace(File.separatorChar, '.');
                                String className = basePackage + "."
                                        + relative.substring(0, relative.length() - ".class".length());
                                try {
                                    // initialize=false：扫描阶段只看注解，不触发静态初始化
                                    Class<?> clazz = Class.forName(className, false, cl);
                                    if (clazz.isAnnotationPresent(Component.class)
                                            && !clazz.isInterface() && !clazz.isAnnotation()) {
                                        register(clazz);
                                    }
                                } catch (ClassNotFoundException e) {
                                    throw new IllegalStateException("扫描到无法加载的类：" + className, e);
                                }
                            });
                }
            }
            if (!found) {
                throw new IllegalArgumentException("包不存在或不在 classpath 上：" + basePackage);
            }
        } catch (Exception e) {
            if (e instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("包扫描失败：" + basePackage, e);
        }
        return this;
    }

    /**
     * 刷新容器：先建切面、收集通知，再急切地创建其余全部单例。
     * 为什么默认急切创建：配置错误在启动期就暴露，而不是等第一个请求进来才炸。
     */
    public synchronized void refresh() {
        if (refreshed) {
            return;
        }
        // 1) 切面先行：没有通知列表，就没法判断其他 Bean 要不要代理。
        //    （若切面依赖了普通 Bean，那个 Bean 会在代理工厂就绪前被创建而不被织入，
        //     这是本简版的已知限制；真实 Spring 靠 BeanPostProcessor 链解决。）
        List<AspectAdvice> advices = new ArrayList<>();
        for (BeanDefinition def : definitions.values()) {
            if (def.type().isAnnotationPresent(lab.springmini.annotation.Aspect.class)) {
                Object aspect = createBean(def.name());
                int order = def.type().isAnnotationPresent(Order.class)
                        ? def.type().getAnnotation(Order.class).value()
                        : Integer.MAX_VALUE;
                for (var method : def.type().getDeclaredMethods()) {
                    var around = method.getAnnotation(lab.springmini.annotation.Around.class);
                    if (around != null) {
                        if (method.getParameterCount() != 1
                                || !ProceedingJoinPoint.class.isAssignableFrom(method.getParameterTypes()[0])) {
                            throw new IllegalStateException("@Around 方法必须只有一个 ProceedingJoinPoint 参数："
                                    + def.type().getSimpleName() + "." + method.getName());
                        }
                        advices.add(new AspectAdvice(aspect, method, around.value(), order));
                    }
                }
            }
        }
        proxyFactory = new AopProxyFactory(advices, txManager);
        // 2) 创建其余全部单例
        for (String name : List.copyOf(definitions.keySet())) {
            createBean(name);
        }
        refreshed = true;
    }

    /** 按类型取 Bean：候选必须唯一，否则报错并列出候选（真实 Spring 此时需要 @Qualifier）。 */
    @SuppressWarnings("unchecked")
    public <T> T getBean(Class<T> type) {
        ensureRefreshed();
        List<String> candidates = candidateNames(type);
        if (candidates.size() == 1) {
            return (T) createBean(candidates.get(0));
        }
        if (candidates.isEmpty()) {
            // 定义里没有，再看看现成单例（如 txManager）
            for (Object bean : singletonObjects.values()) {
                if (type.isInstance(bean)) {
                    return (T) bean;
                }
            }
            throw new NoSuchBeanException("找不到类型为 " + type.getName() + " 的 Bean");
        }
        throw new NoSuchBeanException("类型 " + type.getName() + " 有多个候选 " + candidates
                + "，请用 getBean(String) 按名称取");
    }

    public Object getBean(String name) {
        ensureRefreshed();
        if (!definitions.containsKey(name) && !singletonObjects.containsKey(name)) {
            throw new NoSuchBeanException("找不到名为 " + name + " 的 Bean，已注册：" + definitions.keySet());
        }
        return createBean(name);
    }

    public boolean containsBean(String name) {
        return definitions.containsKey(name) || singletonObjects.containsKey(name);
    }

    public List<String> beanNames() {
        return List.copyOf(definitions.keySet());
    }

    public TxManager txManager() {
        return txManager;
    }

    @Override
    public void close() {
        singletonObjects.clear();
        earlySingletonObjects.clear();
        singletonFactories.clear();
        definitions.clear();
        refreshed = false;
    }

    // ================= Bean 创建主流程 =================

    /**
     * 取单例，必要时创建。先查三级缓存，查不到才真正创建——
     * 循环依赖时对方拿到的正是从三级缓存工厂里生产出的早期引用。
     */
    private Object createBean(String name) {
        Object existing = getSingleton(name);
        if (existing != null) {
            return existing;
        }
        BeanDefinition def = definitions.get(name);
        if (def == null) {
            throw new NoSuchBeanException("找不到名为 " + name + " 的 Bean 定义");
        }
        if (constructorCreating.contains(name)) {
            // 对象还没造出来就又被依赖：构造器循环依赖，无解，直接报错并给出链条
            List<String> chain = new ArrayList<>(creationStack);
            chain.add(name);
            throw new BeanCurrentlyInCreationException(
                    "构造器循环依赖，无法创建：" + String.join(" -> ", chain)
                            + "。构造器注入要求依赖先完整存在，对象尚未实例化时没有任何引用可提前暴露；"
                            + "改用字段/setter 注入可由三级缓存解开。");
        }
        creationStack.addLast(name);
        try {
            // 第一步：实例化（构造器注入在这一步解析参数）
            constructorCreating.add(name);
            Object rawBean;
            try {
                rawBean = instantiate(def);
            } finally {
                constructorCreating.remove(name);
            }
            // 第二步：把「早期引用工厂」放进三级缓存。
            // 此时对象已存在但字段还没填；若填充过程中有人循环依赖回来，
            // 工厂会被调用，生产出早期引用（需要 AOP 时是代理）。
            singletonFactories.put(name, () -> earlyReference(name, rawBean));
            // 第三步：属性填充（字段注入）
            populateFields(rawBean);
            // 第四步：初始化后织入 AOP。若早期代理已被创建，必须复用同一个，
            // 否则循环依赖方手里的对象和单例池里的不是同一个，单例语义就破了。
            Object exposed = earlyProxyCache.get(name);
            if (exposed == null) {
                exposed = proxyFactory == null ? rawBean : proxyFactory.wrapIfNeeded(rawBean);
            }
            // 第五步：进一级缓存，清理二、三级
            singletonObjects.put(name, exposed);
            earlySingletonObjects.remove(name);
            singletonFactories.remove(name);
            return exposed;
        } catch (RuntimeException e) {
            // 创建失败要清掉早期暴露的痕迹，避免后续拿到半成品
            earlySingletonObjects.remove(name);
            singletonFactories.remove(name);
            earlyProxyCache.remove(name);
            throw e;
        } finally {
            creationStack.removeLast();
        }
    }

    /** 按一、二、三级顺序查缓存；三级命中时把工厂产物提升到二级。 */
    private Object getSingleton(String name) {
        Object bean = singletonObjects.get(name);
        if (bean != null) {
            return bean;
        }
        bean = earlySingletonObjects.get(name);
        if (bean != null) {
            return bean;
        }
        Supplier<Object> factory = singletonFactories.get(name);
        if (factory != null) {
            bean = factory.get();
            earlySingletonObjects.put(name, bean);
            singletonFactories.remove(name);
            return bean;
        }
        return null;
    }

    /** 生产早期引用：需要 AOP 就提前建代理并缓存，保证全程同一个对象。 */
    private Object earlyReference(String name, Object rawBean) {
        return earlyProxyCache.computeIfAbsent(name,
                k -> proxyFactory == null ? rawBean : proxyFactory.wrapIfNeeded(rawBean));
    }

    /** 实例化：优先 @Autowired 构造器，其次唯一构造器，再次无参构造器。 */
    private Object instantiate(BeanDefinition def) {
        Constructor<?> constructor = chooseConstructor(def.type());
        Class<?>[] paramTypes = constructor.getParameterTypes();
        Object[] args = new Object[paramTypes.length];
        for (int i = 0; i < paramTypes.length; i++) {
            args[i] = resolveDependency(paramTypes[i], null, def.name());
        }
        try {
            constructor.setAccessible(true);
            return constructor.newInstance(args);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("Bean " + def.name() + " 构造器抛出异常", e.getTargetException());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Bean " + def.name() + " 实例化失败", e);
        }
    }

    private Constructor<?> chooseConstructor(Class<?> type) {
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        for (Constructor<?> c : constructors) {
            if (c.isAnnotationPresent(Autowired.class)) {
                return c;
            }
        }
        if (constructors.length == 1) {
            return constructors[0]; // 单构造器时 Spring 也允许省略 @Autowired
        }
        for (Constructor<?> c : constructors) {
            if (c.getParameterCount() == 0) {
                return c;
            }
        }
        throw new IllegalStateException(type.getName()
                + " 有多个构造器且无 @Autowired 标记、无无参构造器，容器不知道用哪个");
    }

    /** 字段注入：遍历类层级里所有 @Autowired 字段，按类型解析后反射赋值。 */
    private void populateFields(Object bean) {
        for (Class<?> c = bean.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!field.isAnnotationPresent(Autowired.class)) {
                    continue;
                }
                Object dependency = resolveDependency(field.getType(), field.getName(),
                        bean.getClass().getSimpleName());
                try {
                    field.setAccessible(true); // private 字段也能注入，靠的就是这一句
                    field.set(bean, dependency);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("字段注入失败：" + field, e);
                }
            }
        }
    }

    /**
     * 按类型解析依赖：定义里找唯一候选；多个候选时先用字段名对 Bean 名
     * （Spring byType 失败后 byName 的简化版），对不上就报错。
     */
    private Object resolveDependency(Class<?> type, String nameHint, String requestingBean) {
        List<String> candidates = candidateNames(type);
        if (candidates.size() == 1) {
            return createBean(candidates.get(0));
        }
        if (candidates.size() > 1) {
            if (nameHint != null && candidates.contains(nameHint)) {
                return createBean(nameHint);
            }
            throw new NoSuchBeanException(requestingBean + " 依赖的 " + type.getName()
                    + " 有多个候选 " + candidates + "，无法决定注入哪个");
        }
        for (Map.Entry<String, Object> entry : singletonObjects.entrySet()) {
            if (type.isInstance(entry.getValue())) {
                return entry.getValue();
            }
        }
        throw new NoSuchBeanException(requestingBean + " 依赖的 " + type.getName()
                + " 没有对应的 Bean 定义（忘了 @Component 或没被扫描到？）");
    }

    private List<String> candidateNames(Class<?> type) {
        List<String> result = new ArrayList<>();
        for (BeanDefinition def : definitions.values()) {
            if (type.isAssignableFrom(def.type())) {
                result.add(def.name());
            }
        }
        return result;
    }

    private void ensureRefreshed() {
        if (!refreshed) {
            refresh();
        }
    }

    private static String beanNameOf(Class<?> clazz) {
        Component component = clazz.getAnnotation(Component.class);
        if (component != null && !component.value().isBlank()) {
            return component.value();
        }
        String simple = clazz.getSimpleName();
        // 首字母小写；但前两个字母都大写（如 URLService）时保持原样，和 JavaBeans 规范一致
        if (simple.length() > 1 && Character.isUpperCase(simple.charAt(0))
                && Character.isUpperCase(simple.charAt(1))) {
            return simple;
        }
        return Character.toLowerCase(simple.charAt(0)) + simple.substring(1);
    }

}
