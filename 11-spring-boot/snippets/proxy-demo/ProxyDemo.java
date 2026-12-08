import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Framework-free demo of WHY self-invocation bypasses @Transactional / @Cacheable / @Async.
 * Spring AOP wraps your bean in a proxy; advice runs only when a call goes THROUGH the proxy.
 * A call on `this` inside the target never touches the proxy.
 *
 * Run: java ProxyDemo.java   (JDK 21, single-file source launcher)
 */
public class ProxyDemo {

    /** Stand-in for @Transactional. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @interface Tx { }

    interface OrderOps {
        void placeWithPricing(String isin);

        @Tx
        void persist(String isin);
    }

    static final List<String> log = new ArrayList<>();

    /** The target bean. */
    static class OrderOpsImpl implements OrderOps {
        OrderOps self; // filled in for the "fixed" variant only

        @Override
        public void placeWithPricing(String isin) {
            log.add("pricing call for " + isin);
            if (self == null) {
                persist(isin);       // this.persist(): proxy bypassed
            } else {
                self.persist(isin);  // through the proxy: advice applies
            }
        }

        @Override
        public void persist(String isin) {
            log.add("INSERT order " + isin);
        }
    }

    /** What Spring's TransactionInterceptor does, reduced to logging. JDK dynamic proxy = interface-based. */
    static OrderOps proxy(OrderOps target) {
        InvocationHandler handler = (p, method, args) -> {
            boolean tx = method.isAnnotationPresent(Tx.class);
            if (tx) log.add("BEGIN");
            try {
                return method.invoke(target, args);
            } finally {
                if (tx) log.add("COMMIT");
            }
        };
        return (OrderOps) Proxy.newProxyInstance(OrderOps.class.getClassLoader(), new Class<?>[]{OrderOps.class}, handler);
    }

    public static void main(String[] args) {
        OrderOpsImpl target = new OrderOpsImpl();
        OrderOps bean = proxy(target);              // what the container injects elsewhere

        bean.placeWithPricing("IE00B4L5Y983");
        System.out.println("Self-invocation:     " + log);

        log.clear();
        target.self = bean;                         // "inject yourself" (works, but prefer a separate bean)
        bean.placeWithPricing("IE00B4L5Y983");
        System.out.println("Through the proxy:   " + log);

        log.clear();
        bean.persist("US0378331005");               // external caller -> proxy -> advice
        System.out.println("External call:       " + log);
    }
}
