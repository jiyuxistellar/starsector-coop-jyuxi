package coop.testing;
import java.lang.reflect.Proxy;
import java.util.function.BiFunction;
/** API proxy seam for inventory/market simulations. No game runtime or Windows UI is started. */
public final class CoopD11CMFixtures {
 private CoopD11CMFixtures(){}
 public static <T> T api(Class<T> type,BiFunction<String,Object[],Object> answer){
  return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
   if(m.getName().equals("equals"))return p==a[0];
   if(m.getName().equals("hashCode"))return System.identityHashCode(p);
   Object result=answer.apply(m.getName(),a==null?new Object[0]:a);
   return result!=null?result:ProxyDefaults.defaultValue(m.getReturnType());
  }));
 }
}
