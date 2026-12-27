package lab.level2.bean;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bean 生命周期全流程演示（L2）：在 L1 迷你 IoC（lab.springmini）之上，
 * 把单个 Bean 从生到死的每一步摊开并记录事件流水，单测逐条断言顺序。
 *
 * <p>Spring 官方顺序（面试默写版）：
 * <pre>
 * 1 实例化 instantiate        —— 反射调构造器，此时属性全是默认值
 * 2 属性填充 populate         —— 依赖注入（字段/setter），循环依赖三级缓存就在这一步
 * 3 Aware 回调                —— BeanNameAware → BeanClassLoaderAware → BeanFactoryAware
 *                              （ApplicationContextAware 在 BPP 里，顺序更靠后）
 * 4 BeanPostProcessor 前置    —— postProcessBeforeInitialization（@PostConstruct 也在这一步触发，
 *                              它由 CommonAnnotationBeanPostProcessor 处理）
 * 5 初始化 initialize         —— InitializingBean.afterPropertiesSet → 自定义 init-method
 * 6 BeanPostProcessor 后置    —— postProcessAfterInitialization，AOP 代理通常在这一步生成，
 *                              所以注入到别人的可能是代理而非本体
 * 7 使用中                    —— 放入单例池
 * 8 销毁 destroy              —— @PreDestroy → DisposableBean.destroy → 自定义 destroy-method
 *                              （只对单例有效，prototype 容器不管销毁）
 * </pre>
 * 两个高频追问：
 * - 为什么 @PostConstruct 能用注入好的依赖？因为它在第 4 步，属性填充（第 2 步）已完成。
 *   而构造器里依赖还是 null——这正是"构造器注入优于字段注入"的一条理由：
 *   构造器注入的对象一出生就是完整的。
 * - BPP 前置与后置之间隔着初始化：想改属性值用前置，想包代理用后置，
 *   顺序记反了代理就包不到初始化后的状态。
 *
 * <p>本类是独立的极简容器（不依赖 springmini），专注生命周期顺序本身；
 * 事件流水 events() 就是断言对象。
 */
public class BeanLifecycle {

    // ---- 与 Spring 同名的回调接口，语义一一对应 ----
    public interface BeanNameAware {
        void setBeanName(String name);
    }

    public interface BeanFactoryAware {
        void setBeanFactory(BeanLifecycle factory);
    }

    public interface InitializingBean {
        void afterPropertiesSet();
    }

    public interface DisposableBean {
        void destroy();
    }

    public interface BeanPostProcessor {
        default Object postProcessBeforeInitialization(Object bean, String beanName) {
            return bean;
        }

        default Object postProcessAfterInitialization(Object bean, String beanName) {
            return bean;
        }
    }

    /** Bean 定义：类 + setter 注入的属性（值可以是字面量或对其他 Bean 的引用名）+ init/destroy 方法名。 */
    public record BeanDefinition(Class<?> type, Map<String, Object> properties,
                                 String initMethod, String destroyMethod, boolean singleton) {
        public static BeanDefinition of(Class<?> type) {
            return new BeanDefinition(type, Map.of(), null, null, true);
        }

        public BeanDefinition withProperties(Map<String, Object> props) {
            return new BeanDefinition(type, props, initMethod, destroyMethod, singleton);
        }

        public BeanDefinition withInitDestroy(String init, String destroy) {
            return new BeanDefinition(type, properties, init, destroy, singleton);
        }

        public BeanDefinition asPrototype() {
            return new BeanDefinition(type, properties, initMethod, destroyMethod, false);
        }
    }

    /** 属性值用这个包装表示"引用另一个 Bean"，对应 Spring 的 RuntimeBeanReference。 */
    public record Ref(String beanName) {
    }

    private final Map<String, BeanDefinition> definitions = new LinkedHashMap<>();
    private final Map<String, Object> singletons = new LinkedHashMap<>();
    private final List<BeanPostProcessor> postProcessors = new ArrayList<>();
    private final List<String> events = new ArrayList<>();

    public void register(String name, BeanDefinition def) {
        definitions.put(name, def);
    }

    public void addPostProcessor(BeanPostProcessor bpp) {
        postProcessors.add(bpp);
    }

    public List<String> events() {
        return List.copyOf(events);
    }

    public Object getBean(String name) {
        BeanDefinition def = definitions.get(name);
        if (def == null) throw new IllegalArgumentException("没有这个 Bean: " + name);
        if (def.singleton() && singletons.containsKey(name)) return singletons.get(name);
        Object bean = createBean(name, def);
        if (def.singleton()) singletons.put(name, bean);
        return bean;
    }

    private Object createBean(String name, BeanDefinition def) {
        try {
            // 1 实例化
            Object bean = def.type().getDeclaredConstructor().newInstance();
            events.add(name + ":1-实例化");

            // 2 属性填充：setter 注入，Ref 解析为其他 Bean（递归创建）
            for (Map.Entry<String, Object> e : def.properties().entrySet()) {
                Object value = e.getValue() instanceof Ref ref ? getBean(ref.beanName()) : e.getValue();
                invokeSetter(bean, e.getKey(), value);
            }
            if (!def.properties().isEmpty()) events.add(name + ":2-属性填充");

            // 3 Aware 回调
            if (bean instanceof BeanNameAware aware) {
                aware.setBeanName(name);
                events.add(name + ":3-BeanNameAware");
            }
            if (bean instanceof BeanFactoryAware aware) {
                aware.setBeanFactory(this);
                events.add(name + ":3-BeanFactoryAware");
            }

            // 4 BPP 前置（@PostConstruct 在真实 Spring 里也是这一步）
            for (BeanPostProcessor bpp : postProcessors) {
                bean = bpp.postProcessBeforeInitialization(bean, name);
            }
            events.add(name + ":4-BPP前置");

            // 5 初始化：接口回调先于自定义 init-method
            if (bean instanceof InitializingBean init) {
                init.afterPropertiesSet();
                events.add(name + ":5-afterPropertiesSet");
            }
            if (def.initMethod() != null) {
                def.type().getMethod(def.initMethod()).invoke(bean);
                events.add(name + ":5-init-method");
            }

            // 6 BPP 后置（AOP 代理生成点：返回值可能已是代理）
            for (BeanPostProcessor bpp : postProcessors) {
                bean = bpp.postProcessAfterInitialization(bean, name);
            }
            events.add(name + ":6-BPP后置");

            return bean;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("创建 Bean 失败: " + name, e);
        }
    }

    /** 关闭容器：单例按创建逆序销毁（后创建的先销毁，因为它可能依赖先创建的）。 */
    public void close() {
        List<String> names = new ArrayList<>(singletons.keySet());
        for (int i = names.size() - 1; i >= 0; i--) {
            String name = names.get(i);
            Object bean = singletons.get(name);
            BeanDefinition def = definitions.get(name);
            try {
                if (bean instanceof DisposableBean disposable) {
                    disposable.destroy();
                    events.add(name + ":8-DisposableBean.destroy");
                }
                if (def.destroyMethod() != null) {
                    def.type().getMethod(def.destroyMethod()).invoke(bean);
                    events.add(name + ":8-destroy-method");
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("销毁 Bean 失败: " + name, e);
            }
        }
        singletons.clear();
    }

    private void invokeSetter(Object bean, String property, Object value) throws ReflectiveOperationException {
        String setter = "set" + Character.toUpperCase(property.charAt(0)) + property.substring(1);
        for (Method m : bean.getClass().getMethods()) {
            if (m.getName().equals(setter) && m.getParameterCount() == 1
                    && (value == null || wrap(m.getParameterTypes()[0]).isInstance(value))) {
                m.invoke(bean, value);
                return;
            }
        }
        throw new IllegalStateException("找不到 setter: " + bean.getClass().getSimpleName() + "." + setter);
    }

    private static Class<?> wrap(Class<?> c) {
        if (!c.isPrimitive()) return c;
        return switch (c.getName()) {
            case "int" -> Integer.class;
            case "long" -> Long.class;
            case "boolean" -> Boolean.class;
            default -> c;
        };
    }

    // ---------------------------------------------------------------- 演示 Bean

    /** 演示用订单服务：实现全部回调接口，把每一步都喊出来。 */
    public static class OrderService implements BeanNameAware, BeanFactoryAware, InitializingBean, DisposableBean {
        private String beanName;
        private String shopName;      // 属性注入
        private Object inventory;     // 依赖注入（Ref）
        private boolean ready;

        public void setShopName(String shopName) {
            this.shopName = shopName;
        }

        public void setInventory(Object inventory) {
            this.inventory = inventory;
        }

        @Override
        public void setBeanName(String name) {
            this.beanName = name;
        }

        @Override
        public void setBeanFactory(BeanLifecycle factory) {
            // 真实场景：拿到容器引用做编程式查找；能不用就不用，它破坏 IoC 的被动性
        }

        @Override
        public void afterPropertiesSet() {
            // 到这里依赖已注入完毕，可以做校验/预热
            if (inventory == null) throw new IllegalStateException("inventory 未注入");
        }

        public void init() {
            ready = true;
        }

        @Override
        public void destroy() {
        }

        public void cleanup() {
            ready = false;
        }

        public boolean isReady() {
            return ready;
        }

        public String describe() {
            return beanName + "@" + shopName + " ready=" + ready;
        }
    }

    public static class InventoryService {
    }

    public static void main(String[] args) {
        BeanLifecycle ctx = new BeanLifecycle();
        ctx.addPostProcessor(new BeanPostProcessor() {
        });
        ctx.register("inventoryService", BeanDefinition.of(InventoryService.class));
        ctx.register("orderService", BeanDefinition.of(OrderService.class)
                .withProperties(Map.of("shopName", "赤羽台店", "inventory", new Ref("inventoryService")))
                .withInitDestroy("init", "cleanup"));
        OrderService svc = (OrderService) ctx.getBean("orderService");
        System.out.println(svc.describe());
        ctx.close();
        ctx.events().forEach(e -> System.out.println("  " + e));
    }
}
