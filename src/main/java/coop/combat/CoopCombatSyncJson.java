package coop.combat;
import org.json.*;
/** Confines the game's checked JSON implementation to validated control DTOs. */
final class CoopCombatSyncJson extends JSONObject {
 CoopCombatSyncJson() {super();}
 CoopCombatSyncJson(String text){this();try{var from=new JSONObject(text);for(var keys=from.keys();keys.hasNext();){String key=(String)keys.next();super.put(key,from.get(key));}}catch(JSONException e){throw new IllegalArgumentException("invalid sync JSON",e);}}
 static CoopCombatSyncJson object(JSONArray array,int i){try{return new CoopCombatSyncJson(array.getJSONObject(i).toString());}catch(JSONException e){throw new IllegalArgumentException(e);}}
 @Override public CoopCombatSyncJson put(String k,Object v){try{super.put(k,v);return this;}catch(JSONException e){throw new IllegalArgumentException(e);}}
 @Override public CoopCombatSyncJson put(String k,long v){return put(k,Long.valueOf(v));}
 @Override public CoopCombatSyncJson put(String k,int v){return put(k,Integer.valueOf(v));}
 @Override public CoopCombatSyncJson put(String k,boolean v){return put(k,Boolean.valueOf(v));}
 @Override public String getString(String k){try{return super.getString(k);}catch(JSONException e){throw new IllegalArgumentException(e);}}
 @Override public long getLong(String k){try{return super.getLong(k);}catch(JSONException e){throw new IllegalArgumentException(e);}}
 @Override public int getInt(String k){try{return super.getInt(k);}catch(JSONException e){throw new IllegalArgumentException(e);}}
 @Override public JSONArray getJSONArray(String k){try{return super.getJSONArray(k);}catch(JSONException e){throw new IllegalArgumentException(e);}}
}
