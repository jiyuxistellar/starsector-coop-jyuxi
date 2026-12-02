package coop.rewards;
import org.json.JSONException;
import java.util.*;
/** Narrow unchecked adapter around the engine's checked-exception JSON API. */
final class CoopRewardJson {
 private interface Read<T>{T get()throws JSONException;}
 private static <T>T read(Read<T> operation){try{return operation.get();}catch(JSONException ex){throw new IllegalArgumentException("invalid shared reward JSON",ex);}}
 private static Object raw(Object v){return v instanceof ObjectValue o?o.value:v instanceof ArrayValue a?a.value:v;}
 static final class ObjectValue {
  final org.json.JSONObject value;
  ObjectValue(){value=new org.json.JSONObject();}ObjectValue(String text){value=read(()->new org.json.JSONObject(text));}private ObjectValue(org.json.JSONObject v){value=v;}
  ObjectValue put(String key,Object v){read(()->value.put(key,raw(v)));return this;}
  void remove(String key){value.remove(key);}
  boolean has(String k){return value.has(k);}String getString(String k){return read(()->value.getString(k));}boolean getBoolean(String k){return read(()->value.getBoolean(k));}double getDouble(String k){return read(()->value.getDouble(k));}int getInt(String k){return read(()->value.getInt(k));}
  ObjectValue getJSONObject(String k){return new ObjectValue(read(()->value.getJSONObject(k)));}ArrayValue getJSONArray(String k){return new ArrayValue(read(()->value.getJSONArray(k)));}
  Iterator<?> keys(){return value.keys();}public String toString(){return value.toString();}
 }
 static final class ArrayValue {
  final org.json.JSONArray value;ArrayValue(){value=new org.json.JSONArray();}ArrayValue(Collection<?> c){value=new org.json.JSONArray();for(Object v:c)value.put(raw(v));}private ArrayValue(org.json.JSONArray v){value=v;}
  int length(){return value.length();}ArrayValue put(Object v){value.put(raw(v));return this;}String getString(int i){return read(()->value.getString(i));}double getDouble(int i){return read(()->value.getDouble(i));}ObjectValue getJSONObject(int i){return new ObjectValue(read(()->value.getJSONObject(i)));}public String toString(){return value.toString();}
 }
}
