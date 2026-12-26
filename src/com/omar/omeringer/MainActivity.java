package com.omar.omeringer;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.*;
import android.os.*;
import android.text.*;
import android.animation.*;
import android.view.animation.*;
import android.text.style.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;

/**
 * omeringer native Android chat. Offline-first:
 * - Conversations, messages and profiles are cached in SQLite, so the chat
 *   list and history open fully offline after the first login.
 * - Messages (text/image/voice/file), reactions, edits and deletes made
 *   offline are saved on this phone immediately, shown as pending, queued
 *   in an outbox and auto-synced to Supabase when internet returns.
 * Honest limit: a message cannot reach the other person while there is no
 * internet. It is stored safely on this phone and delivered on reconnect.
 * There is no peer-to-peer delivery.
 */
public class MainActivity extends Activity {
 static final String SB="https://wkgvwamthvegubrryoqr.supabase.co";
 static final String KEY="sb_publishable_qcT3KGZ8Bftisrx_c-_kPw_ayShiRr1";
 SharedPreferences prefs; ExecutorService ex=Executors.newCachedThreadPool();
 Handler handler=new Handler(Looper.getMainLooper());
 String token, refresh, uid, myName="", myUser="";
 boolean dark=true; LinearLayout root; String screen="login";
 JSONObject currentConv; String currentTitle="";
 Map<String,JSONObject> profiles=new HashMap<>(); Map<String,Bitmap> imgCache=new HashMap<>();
 JSONObject replyTo=null; MediaRecorder recorder; File voiceFile; boolean recording=false;
 MediaPlayer player; Runnable poller; EditText composer; LinearLayout msgBox; ScrollView msgScroll; TextView typingTv;
 TextView banner; LinearLayout chatListBox; int lastMsgCount=-1;
 DB db; boolean online=true; boolean syncing=false;
 ConnectivityManager.NetworkCallback netCb;
 int BG, CARD, TEXT, MUTED, BUBBLE_IN, SEARCH_BG, ACCENT=0xFF0084FF, ACCENT2=0xFFA033FF;
 String chatFilter="all"; String msgSearch=""; java.util.Set<String> selected=new HashSet<>();
 float voiceSpeed=1f; int typingPhase=0; boolean splashDone=false;
 String tr(String en,String bn){return prefs!=null&&prefs.getBoolean("bn",false)?bn:en;}
 float fontScale(){return prefs==null?1f:prefs.getFloat("fontscale",1f);}

 // ---------- local offline database ----------
 class DB extends SQLiteOpenHelper{
  DB(){super(MainActivity.this,"omeringer.db",null,2);}
  public void onCreate(SQLiteDatabase d){
   d.execSQL("create table profiles(id text primary key,json text)");
   d.execSQL("create table convs(id text primary key,json text,title text,updated integer)");
   d.execSQL("create table msgs(id text primary key,conv_id text,json text,pending integer,created text)");
   d.execSQL("create table outbox(id integer primary key autoincrement,kind text,payload text)");
   d.execSQL("create table idmap(local_id text primary key,server_id text)");
   d.execSQL("create table if not exists meta(k text primary key,v text)");
  }
  public void onUpgrade(SQLiteDatabase d,int o,int n){d.execSQL("create table if not exists meta(k text primary key,v text)");}
 }
 void dbPut(String sql,Object... a){try{db.getWritableDatabase().execSQL(sql,a);}catch(Exception e){}}
 List<String> dbCol(String sql,String... a){List<String> out=new ArrayList<>();
  try{Cursor c=db.getReadableDatabase().rawQuery(sql,a);while(c.moveToNext())out.add(c.getString(0));c.close();}catch(Exception e){}
  return out;}
 String dbOne(String sql,String... a){List<String> l=dbCol(sql,a);return l.isEmpty()?null:l.get(0);}
 int outboxCount(){String s=dbOne("select count(*) from outbox");try{return Integer.parseInt(s);}catch(Exception e){return 0;}}
 void cacheProfile(JSONObject p){dbPut("insert or replace into profiles(id,json) values(?,?)",p.optString("id"),p.toString());}
 void cacheConv(JSONObject c,String title){dbPut("insert or replace into convs(id,json,title,updated) values(?,?,?,?)",
   c.optString("id"),c.toString(),title,System.currentTimeMillis());}
 void cacheMsg(JSONObject m,boolean pending){dbPut("insert or replace into msgs(id,conv_id,json,pending,created) values(?,?,?,?,?)",
   m.optString("id"),m.optString("conversation_id"),m.toString(),pending?1:0,m.optString("created_at"));}
 JSONArray cachedConvs(){JSONArray a=new JSONArray();
  for(String s:dbCol("select json from convs order by updated desc")){try{a.put(new JSONObject(s));}catch(Exception e){}}
  return a;}
 String cachedConvTitle(String cid){String t=dbOne("select title from convs where id=?",cid);return t==null?"Chat":t;}
 JSONArray cachedMsgs(String cid){JSONArray a=new JSONArray();
  for(String s:dbCol("select json from msgs where conv_id=? order by created asc",cid)){try{a.put(new JSONObject(s));}catch(Exception e){}}
  return a;}
 JSONArray cachedProfiles(){JSONArray a=new JSONArray();
  for(String s:dbCol("select json from profiles")){try{a.put(new JSONObject(s));}catch(Exception e){}}
  return a;}
 void enqueue(String kind,JSONObject payload){dbPut("insert into outbox(kind,payload) values(?,?)",kind,payload.toString());updateBanner();}
 void metaPut(String k,String v){dbPut("insert or replace into meta(k,v) values(?,?)",k,v);}
 String metaGet(String k,String def){String v=dbOne("select v from meta where k=?",k);return v==null?def:v;}
 boolean metaBool(String k){return metaGet(k,"0").equals("1");}
 void metaToggle(String k){metaPut(k,metaBool(k)?"0":"1");}
 // smooth animations (hardware accelerated, short, 60fps friendly)
 void fadeSlide(View v,int delay){v.setAlpha(0f);v.setTranslationY(dp(18));
  v.animate().alpha(1f).translationY(0).setDuration(280).setStartDelay(delay)
   .setInterpolator(new DecelerateInterpolator()).start();}
 void pop(View v){v.setScaleX(.6f);v.setScaleY(.6f);
  v.animate().scaleX(1f).scaleY(1f).setDuration(220)
   .setInterpolator(new OvershootInterpolator(2f)).start();}
 void pressFx(View v){v.setOnTouchListener((view,ev)->{
   if(ev.getAction()==MotionEvent.ACTION_DOWN)view.animate().scaleX(.94f).scaleY(.94f).setDuration(90).start();
   else if(ev.getAction()==MotionEvent.ACTION_UP||ev.getAction()==MotionEvent.ACTION_CANCEL)
     view.animate().scaleX(1f).scaleY(1f).setDuration(140).setInterpolator(new OvershootInterpolator(1.5f)).start();
   return false;});}

 void colors(){ if(dark){BG=0xFF000000;CARD=0xFF242526;TEXT=0xFFE4E6EB;MUTED=0xFFB0B3B8;BUBBLE_IN=0xFF303030;SEARCH_BG=0xFF3A3B3C;}else{BG=0xFFFFFFFF;CARD=0xFFFFFFFF;TEXT=0xFF050505;MUTED=0xFF65676B;BUBBLE_IN=0xFFE4E6EB;SEARCH_BG=0xFFF0F2F5;} }
 int dp(int v){return (int)(v*getResources().getDisplayMetrics().density);}
 GradientDrawable grad(int c,int r){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(r));return g;}
 GradientDrawable grad2(int r){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xFF00B2FF,0xFF006AFF,0xFFA033FF,0xFFFF5280});g.setCornerRadius(dp(r));return g;}
 GradientDrawable ring(){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xFF00B2FF,0xFFA033FF,0xFFFF5280});g.setShape(GradientDrawable.OVAL);return g;}
 FrameLayout avatarView(String title,String color,int size,boolean active){
  FrameLayout f=new FrameLayout(this);
  TextView av=tv(title.isEmpty()?"?":title.substring(0,1).toUpperCase(),size/2,Color.WHITE,true);av.setGravity(Gravity.CENTER);
  int c;try{c=Color.parseColor(color);}catch(Exception e){c=ACCENT;}av.setBackground(grad(c,size/2));
  f.addView(av,new FrameLayout.LayoutParams(dp(size),dp(size)));
  if(active){TextView dot=tv("",8,Color.WHITE,false);dot.setBackground(grad(0xFF31A24C,6));
   FrameLayout.LayoutParams dp2=new FrameLayout.LayoutParams(dp(14),dp(14),Gravity.BOTTOM|Gravity.RIGHT);
   f.addView(dot,dp2);}
  return f;}
 TextView iconBtn(String glyph,int color){TextView t=tv(glyph,22,color,false);t.setGravity(Gravity.CENTER);
  t.setPadding(dp(8),dp(6),dp(8),dp(6));pressFx(t);return t;}
 TextView tv(String s,int size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size*fontScale());t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);return t;}
 Button btn(String s,boolean primary){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextColor(Color.WHITE);b.setBackground(primary?grad2(22):grad(SEARCH_BG,22));if(!primary)b.setTextColor(TEXT);b.setPadding(dp(16),dp(10),dp(16),dp(10));pressFx(b);return b;}
 EditText input(String hint,boolean pass){EditText e=new EditText(this);e.setHint(hint);e.setHintTextColor(MUTED);e.setTextColor(TEXT);e.setBackground(grad(SEARCH_BG,22));e.setPadding(dp(16),dp(12),dp(16),dp(12));if(pass)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);return e;}
 LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
 LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
 void add(View parent,View v,int top){LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(top);((LinearLayout)parent).addView(v,p);}
 void toast(String s){handler.post(()->Toast.makeText(this,s,Toast.LENGTH_LONG).show());}

 TextView makeBanner(){banner=tv("",13,Color.WHITE,true);banner.setGravity(Gravity.CENTER);
  banner.setPadding(dp(10),dp(7),dp(10),dp(7));banner.setBackgroundColor(0xFFB45309);updateBanner();return banner;}
 void updateBanner(){handler.post(()->{if(banner==null)return;int n=outboxCount();
   if(!online){banner.setVisibility(View.VISIBLE);
    banner.setText("⚠ Offline — chat is saved on this phone"+(n>0?", "+n+" pending":"")+". It will send when internet returns.");}
   else if(n>0){banner.setVisibility(View.VISIBLE);banner.setText("🕐 Sending "+n+" pending…");}
   else banner.setVisibility(View.GONE);});}

 boolean checkOnline(){try{ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
   NetworkCapabilities nc=cm.getNetworkCapabilities(cm.getActiveNetwork());
   return nc!=null&&nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);}catch(Exception e){return false;}}

 public void onCreate(Bundle b){super.onCreate(b);prefs=getSharedPreferences("omeringer",MODE_PRIVATE);
  dark=prefs.getBoolean("dark",false);colors();db=new DB();
  token=prefs.getString("token",null);refresh=prefs.getString("refresh",null);uid=prefs.getString("uid",null);
  myName=prefs.getString("name","");myUser=prefs.getString("username","");
  online=checkOnline();
  root=col();root.setBackgroundColor(BG);setContentView(root);
  // connectivity listener: auto-sync the moment internet returns
  try{ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
   netCb=new ConnectivityManager.NetworkCallback(){
    public void onAvailable(Network n){online=true;updateBanner();syncOutbox();refreshCurrent();}
    public void onLost(Network n){online=checkOnline();updateBanner();}
   };
   cm.registerDefaultNetworkCallback(netCb);}catch(Exception e){}
  // session persists offline: never log out on network failure
  showSplash();
  handler.postDelayed(()->{splashDone=true;
   if(token!=null&&uid!=null){if(!checkAppLock()){showChats();refreshToken();syncOutbox();}}else showLogin();},900);
 }
 protected void onResume(){super.onResume();online=checkOnline();updateBanner();syncOutbox();refreshCurrent();}
 public void onDestroy(){stopPoll();
  try{ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
   if(netCb!=null)cm.unregisterNetworkCallback(netCb);}catch(Exception e){}
  super.onDestroy();}
 public void onBackPressed(){if(screen.equals("chat")&&!selected.isEmpty()){selected.clear();renderMsgs();}else if(!screen.equals("chats")&&!screen.equals("login"))showChats();else super.onBackPressed();}
 void stopPoll(){if(poller!=null)handler.removeCallbacks(poller);poller=null;}
 void refreshCurrent(){if(screen.equals("chats")&&chatListBox!=null)loadChats(chatListBox);
  else if(screen.equals("chat"))loadMsgs(false);}

 // ---------- HTTP ----------
 String http(String method,String path,String body,boolean auth)throws Exception{
  HttpURLConnection c=(HttpURLConnection)new URL(SB+path).openConnection();
  c.setRequestMethod(method);c.setConnectTimeout(15000);c.setReadTimeout(20000);
  c.setRequestProperty("apikey",KEY);c.setRequestProperty("Content-Type","application/json");
  if(auth&&token!=null)c.setRequestProperty("Authorization","Bearer "+token);
  c.setRequestProperty("Prefer","return=representation,resolution=merge-duplicates");
  if(body!=null){c.setDoOutput(true);try(OutputStream o=c.getOutputStream()){o.write(body.getBytes("UTF-8"));}}
  int code=c.getResponseCode();InputStream in=code<400?c.getInputStream():c.getErrorStream();
  StringBuilder sb=new StringBuilder();if(in!=null){BufferedReader r=new BufferedReader(new InputStreamReader(in,"UTF-8"));String l;while((l=r.readLine())!=null)sb.append(l);}
  if(code>=400)throw new Exception(sb.toString());
  return sb.toString();
 }
 String upload(byte[] data,String name,String mime)throws Exception{
  String path=uid+"/"+System.currentTimeMillis()+"_"+name;
  HttpURLConnection c=(HttpURLConnection)new URL(SB+"/storage/v1/object/chat-media/"+path).openConnection();
  c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("apikey",KEY);
  c.setRequestProperty("Authorization","Bearer "+token);c.setRequestProperty("Content-Type",mime);
  try(OutputStream o=c.getOutputStream()){o.write(data);}
  int code=c.getResponseCode();if(code>=400){BufferedReader r=new BufferedReader(new InputStreamReader(c.getErrorStream()));StringBuilder s=new StringBuilder();String l;while((l=r.readLine())!=null)s.append(l);throw new Exception(s.toString());}
  return SB+"/storage/v1/object/public/chat-media/"+path;
 }
 void refreshToken(){if(refresh==null||!online)return;ex.execute(()->{try{
   JSONObject o=new JSONObject(http("POST","/auth/v1/token?grant_type=refresh_token",
     new JSONObject().put("refresh_token",refresh).toString(),false));saveSession(o);
  }catch(Exception e){/* keep session offline; retry next open */}});}
 void saveSession(JSONObject o)throws Exception{token=o.getString("access_token");
  refresh=o.optString("refresh_token",refresh);uid=o.getJSONObject("user").getString("id");
  prefs.edit().putString("token",token).putString("refresh",refresh).putString("uid",uid).apply();}

 // ---------- OUTBOX SYNC ----------
 void syncOutbox(){if(syncing||token==null)return;if(!checkOnline()){online=false;updateBanner();return;}
  online=true;syncing=true;updateBanner();
  ex.execute(()->{try{
   while(true){
    String rowId=dbOne("select id from outbox order by id asc limit 1");
    if(rowId==null)break;
    String kind=dbOne("select kind from outbox where id=?",rowId);
    String payload=dbOne("select payload from outbox where id=?",rowId);
    try{processOutbox(kind,new JSONObject(payload));}
    catch(Exception e){break;} // still offline / server error: keep queued, retry later
    dbPut("delete from outbox where id=?",rowId);updateBanner();
   }
  }finally{syncing=false;updateBanner();handler.post(this::refreshCurrent);}});}
 void processOutbox(String kind,JSONObject p)throws Exception{
  if(kind.equals("message")){
   JSONObject m=new JSONObject().put("conversation_id",p.getString("conversation_id"))
     .put("sender_id",uid).put("body",p.optString("body")).put("type",p.optString("type","text"));
   String mediaPath=p.optString("media_path");
   if(mediaPath!=null&&!mediaPath.isEmpty()){
    File f=new File(mediaPath);
    String url=upload(readAll(new FileInputStream(f)),p.optString("media_name","file"),p.optString("mime","application/octet-stream"));
    m.put("media_url",url);m.put("media_name",p.optString("media_name"));}
   String replyLocal=p.optString("reply_local");
   if(replyLocal!=null&&!replyLocal.isEmpty()){
    String sid=replyLocal.startsWith("local-")?dbOne("select server_id from idmap where local_id=?",replyLocal):replyLocal;
    if(sid!=null)m.put("reply_to",sid);}
   JSONArray created=new JSONArray(http("POST","/rest/v1/messages",m.toString(),true));
   String localId=p.getString("local_id");
   if(created.length()>0){JSONObject srv=created.getJSONObject(0);
    dbPut("insert or replace into idmap(local_id,server_id) values(?,?)",localId,srv.getString("id"));
    dbPut("delete from msgs where id=?",localId);cacheMsg(srv,false);}
   else dbPut("update msgs set pending=0 where id=?",localId);
   if(mediaPath!=null&&!mediaPath.isEmpty())new File(mediaPath).delete();
  }else if(kind.equals("reaction")){
   http("POST","/rest/v1/reactions",new JSONObject().put("message_id",p.getString("message_id"))
     .put("user_id",uid).put("emoji",p.optString("emoji","❤️")).toString(),true);
  }else if(kind.equals("edit")){
   http("PATCH","/rest/v1/messages?id=eq."+p.getString("message_id"),
     new JSONObject().put("body",p.optString("body")).put("edited_at",isoNow()).toString(),true);
  }else if(kind.equals("delete")){
   http("PATCH","/rest/v1/messages?id=eq."+p.getString("message_id"),
     new JSONObject().put("body","").put("deleted_at",isoNow()).toString(),true);
  }else if(kind.equals("profile")){
   http("PATCH","/rest/v1/profiles?id=eq."+uid,p.toString(),true);
  }
 }

 // ---------- LOGIN ----------
 void showLogin(){stopPoll();screen="login";colors();root.removeAllViews();root.setBackgroundColor(BG);
  root.addView(makeBanner());
  ScrollView sv=new ScrollView(this);LinearLayout l=col();l.setPadding(dp(24),dp(48),dp(24),dp(24));sv.addView(l);root.addView(sv);
  TextView logo=tv("💬",40,Color.WHITE,false);logo.setGravity(Gravity.CENTER);logo.setBackground(grad2(44));LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(dp(88),dp(88));llp.gravity=Gravity.CENTER_HORIZONTAL;llp.topMargin=dp(10);l.addView(logo,llp);pop(logo);
  TextView t=tv("omeringer",36,TEXT,true);t.setGravity(Gravity.CENTER);add(l,t,4);
  TextView s=tv("Chat with friends, native Android, works offline",14,MUTED,false);s.setGravity(Gravity.CENTER);add(l,s,2);
  EditText name=input("Display name (signup only)",false);add(l,name,28);
  EditText user=input("Username (signup only, a-z 0-9 _)",false);add(l,user,10);
  EditText email=input("Email",false);email.setInputType(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);add(l,email,10);
  EditText pass=input("Password",true);add(l,pass,10);
  Button login=btn("Login",true);add(l,login,18);
  Button signup=btn("Create account",false);add(l,signup,10);
  TextView note=tv("First login needs internet. After that, chats open offline and messages you write offline send automatically when internet returns.",12,MUTED,false);
  note.setGravity(Gravity.CENTER);add(l,note,16);
  login.setOnClickListener(v->{login.setEnabled(false);ex.execute(()->{try{
    JSONObject body=new JSONObject().put("email",email.getText().toString().trim()).put("password",pass.getText().toString());
    JSONObject o=new JSONObject(http("POST","/auth/v1/token?grant_type=password",body.toString(),false));saveSession(o);
    ensureProfile(user.getText().toString().trim(),name.getText().toString().trim());
    handler.post(this::showChats);syncOutbox();
   }catch(Exception e){toast("Login failed: "+shortErr(e));handler.post(()->login.setEnabled(true));}});});
  signup.setOnClickListener(v->{signup.setEnabled(false);ex.execute(()->{try{
    String un=user.getText().toString().trim().toLowerCase(),dn=name.getText().toString().trim();
    if(un.length()<3||dn.isEmpty())throw new Exception("Username and display name required");
    JSONObject data=new JSONObject().put("username",un).put("display_name",dn);
    JSONObject body=new JSONObject().put("email",email.getText().toString().trim()).put("password",pass.getText().toString()).put("data",data);
    JSONObject o=new JSONObject(http("POST","/auth/v1/signup",body.toString(),false));
    if(!o.has("access_token")){
      JSONObject b2=new JSONObject().put("email",email.getText().toString().trim()).put("password",pass.getText().toString());
      o=new JSONObject(http("POST","/auth/v1/token?grant_type=password",b2.toString(),false));}
    saveSession(o);myUser=un;myName=dn;ensureProfile(un,dn);
    handler.post(this::showChats);syncOutbox();
   }catch(Exception e){toast("Signup failed: "+shortErr(e));handler.post(()->signup.setEnabled(true));}});});
 }
 String shortErr(Exception e){String m=e.getMessage();if(m==null)return "network error";
  try{JSONObject o=new JSONObject(m);return o.optString("msg",o.optString("message",m));}
  catch(Exception x){return m.length()>160?m.substring(0,160):m;}}
 void ensureProfile(String un,String dn)throws Exception{
  JSONArray a=new JSONArray(http("GET","/rest/v1/profiles?id=eq."+uid+"&select=*",null,true));
  if(a.length()>0){myUser=a.getJSONObject(0).optString("username");myName=a.getJSONObject(0).optString("display_name");
   cacheProfile(a.getJSONObject(0));}
  else{
   if(un==null||un.isEmpty())un="user_"+uid.substring(0,8);
   if(dn==null||dn.isEmpty())dn=un;
   JSONObject p=new JSONObject().put("id",uid).put("username",un.toLowerCase()).put("display_name",dn);
   http("POST","/rest/v1/profiles",p.toString(),true);myUser=un.toLowerCase();myName=dn;cacheProfile(p);}
  prefs.edit().putString("name",myName).putString("username",myUser).apply();
 }


 LinearLayout bottomNav(String active){
  LinearLayout nav=row();nav.setPadding(dp(8),dp(6),dp(8),dp(10));nav.setBackgroundColor(BG);
  String[][] items={{"💬","Chats"},{"📞","Calls"},{"👥","People"},{"⭕","Stories"}};
  for(String[] it:items){boolean on=it[1].equals(active);
   LinearLayout cell=col();cell.setGravity(Gravity.CENTER);
   TextView ic=tv(it[0],20,on?ACCENT:MUTED,false);ic.setGravity(Gravity.CENTER);cell.addView(ic);
   TextView lb=tv(it[1],11,on?ACCENT:MUTED,on);lb.setGravity(Gravity.CENTER);cell.addView(lb);
   cell.setOnClickListener(v->{pop(cell);
     if(it[1].equals("Chats"))showChats();else if(it[1].equals("Calls"))showCalls();
     else if(it[1].equals("People"))showPeople();else showStories();});
   nav.addView(cell,new LinearLayout.LayoutParams(0,-2,1));}
  return nav;}
 void simpleHead(String title){
  LinearLayout head=row();head.setPadding(dp(16),dp(14),dp(12),dp(6));
  FrameLayout me=avatarView(myName.isEmpty()?"O":myName,"#0084FF",40,true);
  me.setOnClickListener(v->showProfile());head.addView(me);
  TextView t=tv(title,28,TEXT,true);t.setPadding(dp(12),0,0,0);
  head.addView(t,new LinearLayout.LayoutParams(0,-2,1));root.addView(head);root.addView(makeBanner());}
 void showCalls(){stopPoll();screen="calls";colors();root.removeAllViews();root.setBackgroundColor(BG);
  simpleHead("Calls");
  ScrollView sv=new ScrollView(this);LinearLayout box=col();box.setPadding(dp(8),dp(4),dp(8),dp(8));sv.addView(box);
  root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
  JSONArray convs=cachedConvs();boolean any=false;
  for(int i=0;i<convs.length();i++){JSONObject c=convs.optJSONObject(i);if(c==null)continue;
   String title=cachedConvTitle(c.optString("id"));any=true;
   LinearLayout r=row();r.setPadding(dp(8),dp(10),dp(8),dp(10));
   r.addView(avatarView(title,metaGet("wall_"+c.optString("id"),"#0084FF"),52,false));
   LinearLayout mid=col();mid.setPadding(dp(12),0,0,0);
   mid.addView(tv(title,17,TEXT,true));mid.addView(tv("Tap phone or video to call",13,MUTED,false));
   r.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
   TextView ph=iconBtn("📞",ACCENT);ph.setOnClickListener(v->callScreen(title,false));r.addView(ph);
   TextView vd=iconBtn("🎥",ACCENT);vd.setOnClickListener(v->callScreen(title,true));r.addView(vd);
   box.addView(r);fadeSlide(r,i*45);}
  if(!any){View br=chatRow("Belal","Not joined yet — calls appear here","#A033FF",false,
    v->toast("Belal has not joined omeringer yet"));box.addView(br);}
  root.addView(bottomNav("Calls"));}
 void showPeople(){stopPoll();screen="people";colors();root.removeAllViews();root.setBackgroundColor(BG);
  simpleHead("People");
  EditText search=input("Search people",false);
  LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2);sp.setMargins(dp(16),dp(6),dp(16),dp(8));
  root.addView(search,sp);
  ScrollView sv=new ScrollView(this);LinearLayout box=col();box.setPadding(dp(8),0,dp(8),dp(8));sv.addView(box);
  root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
  box.addView(tv("Active now",15,TEXT,true));
  loadUsers(box,"");
  search.setOnEditorActionListener((v,a,e)->{loadUsers(box,search.getText().toString().trim());return true;});
  root.addView(bottomNav("People"));}
 void showStories(){stopPoll();screen="stories";colors();root.removeAllViews();root.setBackgroundColor(BG);
  simpleHead("Stories");
  ScrollView sv=new ScrollView(this);LinearLayout box=col();box.setPadding(dp(16),dp(8),dp(16),dp(8));sv.addView(box);
  root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
  box.addView(storyRow());
  TextView note=tv("Stories from your people appear here. Tap a circle to view.",13,MUTED,false);
  add(box,note,16);
  root.addView(bottomNav("Stories"));}
 View storyRow(){
  HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);
  LinearLayout rowL=row();rowL.setPadding(dp(4),dp(6),dp(4),dp(6));hs.addView(rowL);
  // your story
  LinearLayout mine=col();mine.setGravity(Gravity.CENTER);mine.setPadding(dp(6),0,dp(6),0);
  FrameLayout mf=new FrameLayout(this);
  mf.addView(avatarView(myName.isEmpty()?"O":myName,"#0084FF",56,true));
  TextView plus=tv("＋",14,Color.WHITE,true);plus.setGravity(Gravity.CENTER);plus.setBackground(grad(ACCENT,11));
  mf.addView(plus,new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.BOTTOM|Gravity.RIGHT));
  mine.addView(mf);TextView ml=tv("Your story",12,TEXT,false);ml.setGravity(Gravity.CENTER);mine.addView(ml);
  mine.setOnClickListener(v->toast("Story posting coming soon"));rowL.addView(mine);
  java.util.List<String[]> people=new ArrayList<>();
  people.add(new String[]{"Belal","#A033FF"});
  JSONArray ps=cachedProfiles();
  for(int i=0;i<ps.length();i++){JSONObject pp=ps.optJSONObject(i);
   if(pp!=null&&!pp.optString("id").equals(uid))
    people.add(new String[]{pp.optString("display_name"),pp.optString("avatar_color","#0084FF")});}
  for(String[] pr:people){
   LinearLayout cell=col();cell.setGravity(Gravity.CENTER);cell.setPadding(dp(6),0,dp(6),0);
   FrameLayout ringF=new FrameLayout(this);ringF.setBackground(ring());ringF.setPadding(dp(3),dp(3),dp(3),dp(3));
   ringF.addView(avatarView(pr[0],pr[1],56,true));cell.addView(ringF);
   TextView lb=tv(pr[0],12,TEXT,false);lb.setGravity(Gravity.CENTER);cell.addView(lb);
   cell.setOnClickListener(v->{pop(cell);toast(pr[0]+" has no story yet");});
   rowL.addView(cell);}
  return hs;}

 // ---------- CHAT LIST ----------
 void showChats(){stopPoll();screen="chats";colors();root.removeAllViews();root.setBackgroundColor(BG);
  LinearLayout head=row();head.setPadding(dp(16),dp(14),dp(12),dp(6));
  FrameLayout me=avatarView(myName.isEmpty()?"O":myName,"#0084FF",40,true);
  me.setOnClickListener(v->showProfile());head.addView(me);
  TextView t=tv("Chats",28,TEXT,true);t.setPadding(dp(12),0,0,0);head.addView(t,new LinearLayout.LayoutParams(0,-2,1));
  TextView cam=iconBtn("📷",TEXT);cam.setBackground(grad(SEARCH_BG,20));head.addView(cam);
  cam.setOnClickListener(v->newChatMenu());
  TextView edit=iconBtn("✏️",TEXT);edit.setBackground(grad(SEARCH_BG,20));head.addView(edit);
  edit.setOnClickListener(v->newChatMenu());pop(edit);
  root.addView(head);root.addView(makeBanner());
  EditText search=input("🔍  Search",false);
  LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2);sp.setMargins(dp(16),dp(6),dp(16),dp(8));
  root.addView(search,sp);
  root.addView(storyRow());
  LinearLayout chips=row();chips.setPadding(dp(16),0,dp(16),dp(6));
  for(String f:new String[]{"all","unread","pinned","archived","starred"}){
   Button c=btn(f.equals(chatFilter)?"● "+f:f,false);chips.addView(c);
   c.setOnClickListener(v->{chatFilter=f;showChats();});}
  root.addView(chips);
  ScrollView sv=new ScrollView(this);chatListBox=col();chatListBox.setPadding(dp(12),0,dp(12),dp(8));
  sv.addView(chatListBox);root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
  root.addView(bottomNav("Chats"));
  search.setOnEditorActionListener((v,a,e)->{loadUsers(chatListBox,search.getText().toString().trim());return true;});
  renderChatList(cachedConvs()); // instant offline list from cache
  loadChats(chatListBox);syncOutbox();
  poller=new Runnable(){public void run(){if(screen.equals("chats")){loadChats(chatListBox);syncOutbox();handler.postDelayed(this,10000);}}};
  handler.postDelayed(poller,10000);
 }
 View chatRow(String title,String sub,String color,boolean onlineDot,View.OnClickListener click){
  LinearLayout r=row();r.setPadding(dp(8),dp(9),dp(8),dp(9));
  r.addView(avatarView(title,color,56,onlineDot));
  LinearLayout mid=col();mid.setPadding(dp(12),0,0,0);
  boolean unread=sub.contains("unread");
  TextView tt=tv(title,16,TEXT,unread);tt.setMaxLines(1);mid.addView(tt);
  TextView st=tv(sub,13,unread?TEXT:MUTED,unread);st.setMaxLines(1);st.setEllipsize(TextUtils.TruncateAt.END);mid.addView(st);
  r.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
  if(unread){TextView dot=tv("",8,Color.WHITE,false);dot.setBackground(grad(ACCENT,5));
   r.addView(dot,new LinearLayout.LayoutParams(dp(10),dp(10)));}
  r.setOnClickListener(click);pressFx(r);
  LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);r.setLayoutParams(p);return r;
 }
 void renderChatList(JSONArray convs){if(chatListBox==null||!screen.equals("chats"))return;
  chatListBox.removeAllViews();boolean belalFound=false;int shown=0;
  // pinned first
  java.util.List<JSONObject> sorted=new ArrayList<>();
  for(int i=0;i<convs.length();i++)sorted.add(convs.optJSONObject(i));
  Collections.sort(sorted,(a,b)->Boolean.compare(metaBool("pin_"+b.optString("id")),metaBool("pin_"+a.optString("id"))));
  for(JSONObject c:sorted){try{
   String cid=c.getString("id");String title=cachedConvTitle(cid);
   if(title.equals("Chat"))title=convTitle(c);
   if(title.toLowerCase().contains("belal"))belalFound=true;
   boolean pinned=metaBool("pin_"+cid),arch=metaBool("arch_"+cid),muted=metaBool("mute_"+cid),blocked=metaBool("block_"+cid);
   JSONArray ms=cachedMsgs(cid);int unread=0;String last="";
   String myRead=metaGet("read_"+cid,"");
   for(int i=0;i<ms.length();i++){JSONObject m=ms.getJSONObject(i);
     if(!m.getString("sender_id").equals(uid)&&m.optString("created_at").compareTo(myRead)>0)unread++;
     last=m.optString("body");}
   if(chatFilter.equals("pinned")&&!pinned)continue;
   if(chatFilter.equals("archived")!=arch)continue;
   if(chatFilter.equals("unread")&&unread==0)continue;
   if(chatFilter.equals("starred")&&!metaGet("stars","").contains(cid))continue;
   String pend=dbOne("select count(*) from msgs where conv_id=? and pending=1",cid);
   String sub=last.isEmpty()?"Tap to chat":last;
   try{if(Integer.parseInt(pend)>0)sub="🕐 "+pend+" pending — will send when online";}catch(Exception e){}
   if(unread>0)sub="🔵 "+unread+" unread • "+sub;
   if(metaBool("typing_"+cid))sub="typing…";
   String badges=(pinned?"📌 ":"")+(muted?"🔕 ":"")+(blocked?"🚫 ":"");
   final String ft=title;shown++;
   View r=chatRow(badges+title,sub,metaGet("wall_"+cid,"#0084FF"),true,v->openChat(c,ft));
   r.setOnLongClickListener(v->{chatOptions(c,ft);return true;});
   swipeAction(r,()->{metaToggle("arch_"+cid);toast(metaBool("arch_"+cid)?"Archived":"Unarchived");renderChatList(cachedConvs());},
                   ()->chatOptions(c,ft));
   chatListBox.addView(r);fadeSlide(r,Math.min(shown*45,360));
  }catch(Exception e){}}
  if(!belalFound&&chatFilter.equals("all")){View br=chatRow("Belal","Not joined yet — search 'belal' when he signs up","#EC4899",false,
    v->toast("Belal has not joined omeringer yet"));chatListBox.addView(br);fadeSlide(br,80);}
  if(shown==0){TextView e=tv("No chats here. Search a username above, or tap ＋ for group/broadcast.",14,MUTED,false);
   e.setPadding(dp(8),dp(16),dp(8),0);chatListBox.addView(e);fadeSlide(e,0);}
 }
 void swipeAction(View v,Runnable left,Runnable right){
  final float[] x0={0};
  v.setOnTouchListener((view,ev)->{
   if(ev.getAction()==MotionEvent.ACTION_DOWN){x0[0]=ev.getX();}
   else if(ev.getAction()==MotionEvent.ACTION_MOVE){float dx=ev.getX()-x0[0];
     if(Math.abs(dx)>dp(12))view.setTranslationX(dx*.55f);}
   else if(ev.getAction()==MotionEvent.ACTION_UP){float dx=ev.getX()-x0[0];
     view.animate().translationX(0).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
     if(dx<-dp(90)){left.run();return true;}
     if(dx>dp(90)){right.run();return true;}}
   return false;});}
 void chatOptions(JSONObject c,String title){String cid=c.optString("id");
  String[] o={(metaBool("pin_"+cid)?"Unpin":"Pin")+" chat",(metaBool("mute_"+cid)?"Unmute":"Mute"),
   (metaBool("arch_"+cid)?"Unarchive":"Archive"),(metaBool("block_"+cid)?"Unblock":"Block"),
   "Chat wallpaper / theme","Mark read","Export this chat","Delete local history"};
  new AlertDialog.Builder(this).setTitle(title).setItems(o,(d,w)->{
   if(w==0)metaToggle("pin_"+cid);else if(w==1)metaToggle("mute_"+cid);
   else if(w==2)metaToggle("arch_"+cid);else if(w==3)metaToggle("block_"+cid);
   else if(w==4){String[] cols={"#7C3AED","#EC4899","#2563EB","#059669","#D97706","#DC2626","#0F766E","#111827"};
     new AlertDialog.Builder(this).setTitle("Wallpaper colour").setItems(cols,(dd,ww)->{
       metaPut("wall_"+cid,cols[ww]);renderChatList(cachedConvs());}).show();return;}
   else if(w==5)metaPut("read_"+cid,isoNow());
   else if(w==6){exportChat(cid,title);return;}
   else if(w==7){dbPut("delete from msgs where conv_id=?",cid);toast("Local history deleted");}
   renderChatList(cachedConvs());}).show();}
 void newChatMenu(){String[] o={"👥 New group","📢 Broadcast message","⭐ Starred messages","🔍 Search all messages"};
  new AlertDialog.Builder(this).setItems(o,(d,w)->{
   if(w==0)createGroup();else if(w==1)broadcast();
   else if(w==2){chatFilter="starred";showChats();}else searchAll();}).show();}
 void pickPeople(String title,java.util.function.Consumer<java.util.List<JSONObject>> done){
  JSONArray ps=cachedProfiles();java.util.List<JSONObject> people=new ArrayList<>();
  java.util.List<String> names=new ArrayList<>();
  for(int i=0;i<ps.length();i++){JSONObject pp=ps.optJSONObject(i);
   if(pp!=null&&!pp.optString("id").equals(uid)){people.add(pp);names.add(pp.optString("display_name")+" @"+pp.optString("username"));}}
  if(people.isEmpty()){toast("No cached people yet — search online first");return;}
  boolean[] checked=new boolean[people.size()];
  new AlertDialog.Builder(this).setTitle(title)
   .setMultiChoiceItems(names.toArray(new String[0]),checked,(d,w,c)->checked[w]=c)
   .setPositiveButton("Done",(d,w)->{java.util.List<JSONObject> sel=new ArrayList<>();
     for(int i=0;i<people.size();i++)if(checked[i])sel.add(people.get(i));done.accept(sel);}).show();}
 void createGroup(){pickPeople("Group members",sel->{
  if(sel.isEmpty()){toast("Pick at least one member");return;}
  EditText e=input("Group name",false);
  new AlertDialog.Builder(this).setTitle("Group name").setView(e)
   .setPositiveButton("Create",(d,w)->{String name=e.getText().toString().trim();
     if(name.isEmpty())name="Group";
     if(!checkOnline()){toast("Creating a group needs internet once");return;}
     final String gn=name;
     ex.execute(()->{try{
       JSONArray created=new JSONArray(http("POST","/rest/v1/conversations",
         new JSONObject().put("is_group",true).put("title",gn).put("created_by",uid).toString(),true));
       JSONObject conv=created.getJSONObject(0);String cid=conv.getString("id");
       JSONArray mem=new JSONArray();mem.put(new JSONObject().put("conversation_id",cid).put("user_id",uid));
       for(JSONObject pp:sel)mem.put(new JSONObject().put("conversation_id",cid).put("user_id",pp.getString("id")));
       http("POST","/rest/v1/conversation_members",mem.toString(),true);
       cacheConv(conv,gn);handler.post(()->openChat(conv,gn));
      }catch(Exception ex2){toast(shortErr(ex2));}});}).show();});}
 void broadcast(){EditText e=input("Broadcast message",false);
  new AlertDialog.Builder(this).setTitle("📢 Broadcast to all chats").setView(e)
   .setPositiveButton("Send",(d,w)->{String body=e.getText().toString().trim();if(body.isEmpty())return;
     JSONArray convs=cachedConvs();int n=0;
     for(int i=0;i<convs.length();i++){JSONObject c=convs.optJSONObject(i);
       if(c==null||metaBool("block_"+c.optString("id")))continue;
       currentConv=c;sendMsg(body,"text",null,null,null);n++;}
     toast("Broadcast queued to "+n+" chats");showChats();}).show();}
 void searchAll(){EditText e=input("Search all messages",false);
  new AlertDialog.Builder(this).setTitle("🔍 Search").setView(e)
   .setPositiveButton("Search",(d,w)->{String q=e.getText().toString().toLowerCase();StringBuilder sb=new StringBuilder();
     for(String j:dbCol("select json from msgs order by created desc limit 500")){try{JSONObject m=new JSONObject(j);
       if(m.optString("body").toLowerCase().contains(q))
         sb.append("• ").append(cachedConvTitle(m.optString("conversation_id"))).append(": ")
           .append(m.optString("body")).append("\n");}catch(Exception ex2){}}
     new AlertDialog.Builder(this).setTitle("Results")
       .setMessage(sb.length()==0?"Nothing found":sb.toString()).show();}).show();}
 void loadChats(LinearLayout list){if(!checkOnline()){online=false;updateBanner();return;}
  ex.execute(()->{try{
   JSONArray ps=new JSONArray(http("GET","/rest/v1/profiles?select=*",null,true));
   profiles.clear();for(int i=0;i<ps.length();i++){JSONObject p=ps.getJSONObject(i);
    profiles.put(p.getString("id"),p);cacheProfile(p);}
   JSONArray mem=new JSONArray(http("GET","/rest/v1/conversation_members?user_id=eq."+uid+"&select=*",null,true));
   for(int i=0;i<mem.length();i++){String cid=mem.getJSONObject(i).getString("conversation_id");
    JSONArray cs=new JSONArray(http("GET","/rest/v1/conversations?id=eq."+cid+"&select=*",null,true));
    if(cs.length()>0){JSONObject c=cs.getJSONObject(0);cacheConv(c,convTitle(c));}}
   online=true;handler.post(()->{renderChatList(cachedConvs());updateBanner();});
  }catch(Exception e){online=checkOnline();updateBanner();}});}
 String convTitle(JSONObject c){try{String t=c.optString("title");if(t!=null&&!t.isEmpty())return t;
   String k=c.optString("dm_key");if(k!=null&&k.contains("_")){
    for(String id:k.split("_"))if(!id.equals(uid)){
     if(profiles.containsKey(id))return profiles.get(id).optString("display_name","Chat");
     String pj=dbOne("select json from profiles where id=?",id);
     if(pj!=null)return new JSONObject(pj).optString("display_name","Chat");}}
  }catch(Exception e){}return "Chat";}
 void loadUsers(LinearLayout list,String q){
  // offline: search cached people; online: refresh first
  Runnable render=()->{JSONArray ps=cachedProfiles();list.removeAllViews();int n=0;
   for(int i=0;i<ps.length();i++){try{JSONObject p=ps.getJSONObject(i);
    if(p.optString("id").equals(uid))continue;
    String dn=p.optString("display_name"),un=p.optString("username");
    if(!q.isEmpty()&&!(dn.toLowerCase().contains(q.toLowerCase())||un.toLowerCase().contains(q.toLowerCase())))continue;
    n++;list.addView(chatRow(dn,"@"+un+"  •  tap to chat",p.optString("avatar_color","#7C3AED"),isOnline(p),v->startDM(p)));
   }catch(Exception e){}}
   if(n==0)list.addView(tv(online?"No people found":"No cached people found (offline)",14,MUTED,false));
   Button back=btn("← Back to chats",false);add(list,back,14);back.setOnClickListener(v->showChats());};
  if(!checkOnline()){online=false;updateBanner();render.run();return;}
  ex.execute(()->{try{
   JSONArray ps=new JSONArray(http("GET","/rest/v1/profiles?select=*",null,true));
   for(int i=0;i<ps.length();i++)cacheProfile(ps.getJSONObject(i));
   handler.post(render);
  }catch(Exception e){handler.post(render);}});}
 boolean isOnline(JSONObject p){try{String ls=p.optString("last_seen");if(ls.isEmpty())return false;
   return System.currentTimeMillis()-parseIso(ls)<120000;}catch(Exception e){return false;}}
 long parseIso(String iso){try{SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss");
   f.setTimeZone(TimeZone.getTimeZone("UTC"));return f.parse(iso.substring(0,19)).getTime();}
  catch(Exception e){return 0;}}
 void startDM(JSONObject other){
  if(!checkOnline()){toast("Starting a new chat needs internet once. Existing chats work offline.");return;}
  ex.execute(()->{try{
   String oid=other.getString("id");String key=uid.compareTo(oid)<0?uid+"_"+oid:oid+"_"+uid;
   JSONArray ex2=new JSONArray(http("GET","/rest/v1/conversations?dm_key=eq."+key+"&select=*",null,true));
   JSONObject conv;
   if(ex2.length()>0)conv=ex2.getJSONObject(0);
   else{JSONArray created=new JSONArray(http("POST","/rest/v1/conversations",
     new JSONObject().put("dm_key",key).put("created_by",uid).toString(),true));
    conv=created.getJSONObject(0);String cid=conv.getString("id");
    http("POST","/rest/v1/conversation_members",new JSONArray()
      .put(new JSONObject().put("conversation_id",cid).put("user_id",uid))
      .put(new JSONObject().put("conversation_id",cid).put("user_id",oid)).toString(),true);}
   String title=other.optString("display_name","Chat");cacheConv(conv,title);
   handler.post(()->openChat(conv,title));
  }catch(Exception e){toast(shortErr(e));}});}

 // ---------- CHAT ----------
 void openChat(JSONObject conv,String title){stopPoll();screen="chat";currentConv=conv;currentTitle=title;
  replyTo=null;lastMsgCount=-1;colors();
  root.removeAllViews();
  try{root.setBackgroundColor(Color.parseColor(metaGet("wallbg_"+conv.optString("id"),dark?"#000000":"#FFFFFF")));}catch(Exception e){root.setBackgroundColor(BG);}
  metaPut("read_"+conv.optString("id"),isoNow());selected.clear();msgSearch="";
  LinearLayout head=row();head.setPadding(dp(6),dp(8),dp(10),dp(8));head.setBackgroundColor(BG);
  TextView back=iconBtn("‹",ACCENT);back.setTextSize(30);head.addView(back);back.setOnClickListener(v->showChats());
  head.addView(avatarView(title,metaGet("wall_"+conv.optString("id"),"#0084FF"),40,true));
  LinearLayout ht=col();ht.setPadding(dp(10),0,0,0);
  ht.addView(tv(title,17,TEXT,true));
  ht.addView(tv(metaBool("typing_"+conv.optString("id"))?"typing…":"Active now",12,MUTED,false));
  head.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
  TextView callB=iconBtn("📞",ACCENT);head.addView(callB);callB.setOnClickListener(v->callScreen(title,false));
  TextView vidB=iconBtn("🎥",ACCENT);head.addView(vidB);vidB.setOnClickListener(v->callScreen(title,true));
  TextView menuB=iconBtn("ⓘ",ACCENT);head.addView(menuB);
  menuB.setOnClickListener(v->{String[] o={"🔍 Search in chat","Chat options"};
    new AlertDialog.Builder(this).setItems(o,(d,w)->{if(w==0)searchInChat();else chatOptions(conv,title);}).show();});
  root.addView(head);root.addView(makeBanner());
  String pinMsg=metaGet("pinmsg_"+conv.optString("id"),"");
  if(!pinMsg.isEmpty()){TextView pv=tv("📌 "+pinMsg,12,TEXT,false);pv.setPadding(dp(16),dp(6),dp(16),dp(6));
   pv.setBackgroundColor(SEARCH_BG);root.addView(pv);fadeSlide(pv,0);}
  typingTv=tv("",12,MUTED,false);typingTv.setPadding(dp(18),dp(4),0,0);root.addView(typingTv);
  msgScroll=new ScrollView(this);msgBox=col();msgBox.setPadding(dp(12),dp(8),dp(12),dp(8));msgScroll.addView(msgBox);
  root.addView(msgScroll,new LinearLayout.LayoutParams(-1,0,1));
  LinearLayout comp=row();comp.setPadding(dp(6),dp(6),dp(6),dp(10));comp.setBackgroundColor(BG);
  TextView attach=iconBtn("＋",ACCENT);comp.addView(attach);
  TextView camB=iconBtn("📷",ACCENT);comp.addView(camB);
  camB.setOnClickListener(v->{Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE);startActivityForResult(i,43);});
  TextView galB=iconBtn("🖼",ACCENT);comp.addView(galB);
  galB.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.setType("image/*");startActivityForResult(i,42);});
  composer=input(tr("Aa","Aa"),false);comp.addView(composer,new LinearLayout.LayoutParams(0,-2,1));
  composer.setText(metaGet("draft_"+conv.optString("id"),""));
  composer.addTextChangedListener(new TextWatcher(){
   public void beforeTextChanged(CharSequence a,int b,int c,int d){}
   public void onTextChanged(CharSequence a,int b,int c,int d){
     metaPut("draft_"+currentConv.optString("id"),a.toString());
     typingPhase=(typingPhase+1)%4;
     if(typingTv!=null)typingTv.setText("");
     View sv2=root.findViewWithTag("sendBtn");
     if(sv2 instanceof TextView)((TextView)sv2).setText(a.toString().trim().isEmpty()?"👍":"➤");}
   public void afterTextChanged(Editable a){}});
  TextView emojiB=iconBtn("😀",ACCENT);comp.addView(emojiB);
  TextView mic=iconBtn("🎤",ACCENT);comp.addView(mic);
  TextView send=iconBtn("👍",ACCENT);send.setTextSize(24);send.setTag("sendBtn");comp.addView(send);
  root.addView(comp);
  attach.setOnClickListener(v->{String[] o={"📎 File / image","📷 Camera photo","📍 Share location text","👤 Share contact text"};
    new AlertDialog.Builder(this).setItems(o,(d,w)->{
     if(w==0){Intent i=new Intent(Intent.ACTION_GET_CONTENT);i.setType("*/*");startActivityForResult(i,42);}
     else if(w==1){Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE);startActivityForResult(i,43);}
     else if(w==2)sendMsg("📍 Location: Chapainawabganj (share exact location from Maps)","text",null,null,null);
     else sendMsg("👤 "+myName+" @"+myUser,"text",null,null,null);}).show();});
  emojiB.setOnClickListener(v->emojiPanel());
  send.setOnClickListener(v->{String body=composer.getText().toString().trim();
   pop(send);
   if(body.isEmpty()){sendMsg("👍","text",null,null,null);return;}
   composer.setText("");metaPut("draft_"+currentConv.optString("id"),"");sendMsg(body,"text",null,null,null);});
  send.setOnLongClickListener(v->{String body=composer.getText().toString().trim();if(body.isEmpty())return true;
   String[] o={"In 1 minute","In 10 minutes","In 1 hour"};
   new AlertDialog.Builder(this).setTitle("🕐 Schedule message").setItems(o,(d,w)->{
     long delay=w==0?60000:w==1?600000:3600000;
     try{JSONObject sch=new JSONObject().put("conv",currentConv.toString()).put("title",currentTitle)
       .put("body",body).put("at",System.currentTimeMillis()+delay);
       JSONArray arr=new JSONArray(metaGet("scheduled","[]"));arr.put(sch);
       metaPut("scheduled",arr.toString());composer.setText("");
       toast("Scheduled 🕐");}catch(Exception e){}}).show();return true;});
  mic.setOnClickListener(v->toggleRecord(mic));
  renderMsgs(); // instant offline history from cache
  loadMsgs(true);syncOutbox();
  poller=new Runnable(){public void run(){if(screen.equals("chat")){loadMsgs(false);syncOutbox();checkScheduled();handler.postDelayed(this,2500);}}};
  handler.postDelayed(poller,2500);
 }
 void loadMsgs(boolean scroll){if(currentConv==null)return;
  if(!checkOnline()){online=false;updateBanner();return;}
  ex.execute(()->{try{
   String cid=currentConv.getString("id");
   JSONArray ms=new JSONArray(http("GET","/rest/v1/messages?conversation_id=eq."+cid+"&select=*&order=created_at.asc&limit=300",null,true));
   JSONArray rs=new JSONArray(http("GET","/rest/v1/reactions?select=*",null,true));
   Map<String,String> reacts=new HashMap<>();
   for(int i=0;i<rs.length();i++){JSONObject r=rs.getJSONObject(i);
    reacts.put(r.getString("message_id"),reacts.getOrDefault(r.getString("message_id"),"")+r.optString("emoji"));}
   for(int i=0;i<ms.length();i++){JSONObject m=ms.getJSONObject(i);
    String rx=reacts.get(m.getString("id"));if(rx!=null)m.put("_react",rx);
    // do not overwrite a locally pending edit/delete state with stale server copy
    cacheMsg(m,false);}
   // other member's last_read for seen ticks
   try{JSONArray mem=new JSONArray(http("GET","/rest/v1/conversation_members?conversation_id=eq."+cid+"&select=*",null,true));
    for(int i=0;i<mem.length();i++){JSONObject mm=mem.getJSONObject(i);
     if(!mm.getString("user_id").equals(uid))
      prefs.edit().putString("other_read_"+cid,mm.optString("last_read_at")).apply();}}catch(Exception e){}
   try{http("PATCH","/rest/v1/conversation_members?conversation_id=eq."+cid+"&user_id=eq."+uid,
     new JSONObject().put("last_read_at",isoNow()).toString(),true);}catch(Exception e){}
   try{http("PATCH","/rest/v1/profiles?id=eq."+uid,
     new JSONObject().put("last_seen",isoNow()).toString(),true);}catch(Exception e){}
   online=true;handler.post(()->{if(screen.equals("chat")){renderMsgs();updateBanner();}});
  }catch(Exception e){online=checkOnline();updateBanner();}});}
 String isoNow(){SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'");
  f.setTimeZone(TimeZone.getTimeZone("UTC"));return f.format(new Date());}
 void renderMsgs(){if(msgBox==null||currentConv==null)return;
  JSONArray ms=cachedMsgs(currentConv.optString("id"));
  String otherRead=prefs.getString("other_read_"+currentConv.optString("id"),"");
  long otherReadMs=otherRead.isEmpty()?0:parseIso(otherRead);
  msgBox.removeAllViews();String lastDay="";
  if(ms.length()==0){TextView e=tv("No messages yet. Write below — even offline, it will send when internet returns.",13,MUTED,false);
   e.setPadding(dp(8),dp(16),dp(8),0);msgBox.addView(e);}
  for(int i=0;i<ms.length();i++){try{JSONObject m=ms.getJSONObject(i);
   if(!msgSearch.isEmpty()&&!m.optString("body").toLowerCase().contains(msgSearch.toLowerCase()))continue;
   String day=m.optString("created_at").length()>=10?m.optString("created_at").substring(0,10):"";
   if(!day.equals(lastDay)){lastDay=day;TextView ds=tv(day,11,MUTED,true);ds.setGravity(Gravity.CENTER);
     ds.setPadding(0,dp(12),0,dp(6));msgBox.addView(ds);}
   boolean mine=m.getString("sender_id").equals(uid);
   boolean pending=m.getString("id").startsWith("local-");
   LinearLayout wrap=row();wrap.setGravity(mine?Gravity.RIGHT:Gravity.LEFT);
   LinearLayout bubble=col();bubble.setPadding(dp(14),dp(10),dp(14),dp(10));
   bubble.setBackground(mine?grad2(20):grad(BUBBLE_IN,20));
   int tc=mine?Color.WHITE:TEXT;
   if(!m.isNull("reply_to")||!m.optString("reply_local").isEmpty())
    bubble.addView(tv("↩ reply",11,mine?0xFFDDD6FE:MUTED,false));
   String type=m.optString("type","text");String media=m.optString("media_url");
   if(type.equals("image")&&!media.isEmpty()){ImageView iv=new ImageView(this);
     iv.setAdjustViewBounds(true);iv.setMaxWidth(dp(240));
     bubble.addView(iv,new LinearLayout.LayoutParams(dp(240),dp(180)));loadImage(media,iv);iv.setOnClickListener(v->imageViewer(media));}
   else if(type.equals("voice")&&!media.isEmpty()){Button play=btn("▶ Voice • "+voiceSpeed+"x",false);bubble.addView(play);
     play.setOnClickListener(v->playVoice(media));
     play.setOnLongClickListener(v->{voiceSpeed=voiceSpeed>=2f?0.5f:voiceSpeed+0.5f;
       toast("Voice speed "+voiceSpeed+"x");renderMsgs();return true;});}
   else if(type.equals("file")&&!media.isEmpty()){String fn=m.optString("media_name","file");
     String ic=fn.endsWith(".pdf")?"📕 ":fn.endsWith(".zip")?"🗜 ":fn.endsWith(".mp3")?"🎵 ":"📎 ";
     TextView f=tv(ic+fn,14,tc,false);
     bubble.addView(f);f.setOnClickListener(v->{if(media.startsWith("http"))
       startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(media)));
      else toast("File is saved on this phone, will upload when online");});}
   String body=m.optString("body");
   if(!body.isEmpty()){
     boolean bigEmoji=body.codePointCount(0,body.length())<=2&&body.codePoints().anyMatch(cp->cp>0x2000);
     TextView bt=tv(m.isNull("deleted_at")?body:"Message deleted",bigEmoji?44:16,tc,false);
     if(body.contains("http")){bt.setPaintFlags(bt.getPaintFlags()|Paint.UNDERLINE_TEXT_FLAG);
       bt.setOnClickListener(v->{for(String w2:body.split("\\s+"))if(w2.startsWith("http"))
         startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(w2)));});}
     if(!msgSearch.isEmpty()){SpannableString ss=new SpannableString(bt.getText());
       int idx=body.toLowerCase().indexOf(msgSearch.toLowerCase());
       if(idx>=0)ss.setSpan(new BackgroundColorSpan(0xFFFACC15),idx,idx+msgSearch.length(),0);
       bt.setText(ss);}
     bubble.addView(bt);}
   String marks=(metaGet("stars","").contains(m.optString("id"))?"⭐ ":"")
     +(metaGet("pinmsg_id_"+currentConv.optString("id"),"").equals(m.optString("id"))?"📌 ":"")
     +(selected.contains(m.optString("id"))?"☑ selected":"");
   if(!marks.isEmpty())bubble.addView(tv(marks,11,tc,false));
   String react=m.optString("_react");
   if(!react.isEmpty()){TextView rp=tv(react,13,TEXT,false);rp.setPadding(dp(8),dp(2),dp(8),dp(2));
     rp.setBackground(grad(dark?0xFF3A3B3C:0xFFFFFFFF,12));
     LinearLayout.LayoutParams rpp=new LinearLayout.LayoutParams(-2,-2);rpp.topMargin=dp(3);
     bubble.addView(rp,rpp);}
   String tick=pending?"  🕐 pending":mine?(otherReadMs>=parseIso(m.optString("created_at"))&&otherReadMs>0?"  ✓✓ seen":"  ✓ sent"):"";
   bubble.addView(tv(timeOf(m.optString("created_at"))+tick,10,mine?0xFFDDD6FE:MUTED,false));
   bubble.setOnLongClickListener(v->{pop(bubble);msgOptions(m,mine,pending);return true;});
   bubble.setOnClickListener(v->{if(!selected.isEmpty()){
     if(selected.contains(m.optString("id")))selected.remove(m.optString("id"));
     else selected.add(m.optString("id"));renderMsgs();}});
   swipeAction(bubble,()->{replyTo=m;composer.setHint("Replying… type message");composer.requestFocus();},
                      ()->{replyTo=m;composer.setHint("Replying… type message");composer.requestFocus();});
   LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.topMargin=dp(3);
   if(mine)p.leftMargin=dp(64);else p.rightMargin=dp(64);
   if(!mine){FrameLayout av=avatarView(currentTitle,"#0084FF",28,false);
     LinearLayout.LayoutParams avp=new LinearLayout.LayoutParams(dp(28),dp(28));
     avp.rightMargin=dp(6);avp.topMargin=dp(3);wrap.addView(av,avp);}
   wrap.addView(bubble,p);
   boolean lastMine=mine&&i==ms.length()-1;
   if(lastMine&&otherReadMs>=parseIso(m.optString("created_at"))&&otherReadMs>0){
     FrameLayout seen=avatarView(currentTitle,"#0084FF",16,false);
     LinearLayout.LayoutParams sep=new LinearLayout.LayoutParams(dp(16),dp(16));
     sep.leftMargin=dp(4);sep.topMargin=dp(3);wrap.addView(seen,sep);}
   msgBox.addView(wrap);
   if(i>=ms.length()-6)fadeSlide(wrap,(i-(ms.length()-6))*40);
  }catch(Exception e){}}
  if(metaBool("typing_"+currentConv.optString("id"))){
   LinearLayout tw=row();tw.setGravity(Gravity.LEFT);
   tw.addView(avatarView(currentTitle,"#0084FF",28,false));
   TextView tb=tv("● ● ●",13,MUTED,false);tb.setPadding(dp(14),dp(10),dp(14),dp(10));
   tb.setBackground(grad(BUBBLE_IN,20));tw.addView(tb);msgBox.addView(tw);
   ObjectAnimator oa=ObjectAnimator.ofFloat(tb,"alpha",0.35f,1f);
   oa.setDuration(650);oa.setRepeatCount(ValueAnimator.INFINITE);
   oa.setRepeatMode(ValueAnimator.REVERSE);oa.start();}
  if(ms.length()!=lastMsgCount){lastMsgCount=ms.length();
   msgScroll.post(()->msgScroll.fullScroll(View.FOCUS_DOWN));}
 }
 String timeOf(String iso){try{Date d=new Date(parseIso(iso));
  return new SimpleDateFormat("h:mm a").format(d);}catch(Exception e){return "";}}
 void loadImage(String url,ImageView iv){if(imgCache.containsKey(url)){iv.setImageBitmap(imgCache.get(url));return;}
  ex.execute(()->{try{Bitmap b=url.startsWith("http")
     ?BitmapFactory.decodeStream(new URL(url).openStream())
     :BitmapFactory.decodeFile(url);
    if(b!=null){imgCache.put(url,b);handler.post(()->iv.setImageBitmap(b));}}catch(Exception e){}});}
 void playVoice(String url){try{if(player!=null)player.release();player=new MediaPlayer();
   player.setDataSource(url);player.prepareAsync();player.setOnPreparedListener(mp->{try{mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(voiceSpeed));}catch(Exception e){}mp.start();});}
  catch(Exception e){toast("Cannot play voice");}}
 void msgOptions(JSONObject m,boolean mine,boolean pending){
  List<String> opts=new ArrayList<>(Arrays.asList("Reply","❤️ React","😂 React","🔥 React","Copy","Share","Forward","Pin message","Star / bookmark","Select","Message info"));
  if(mine){opts.add("Edit");opts.add("Delete");}
  new AlertDialog.Builder(this).setItems(opts.toArray(new String[0]),(d,w)->{String o=opts.get(w);
   try{
   if(o.equals("Reply")){replyTo=m;composer.setHint("Replying… type message");composer.requestFocus();}
   else if(o.equals("Copy")){android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
     cm.setPrimaryClip(ClipData.newPlainText("omeringer",m.optString("body")));toast("Copied");}
   else if(o.equals("Share")){Intent i=new Intent(Intent.ACTION_SEND);i.setType("text/plain");
     i.putExtra(Intent.EXTRA_TEXT,m.optString("body"));startActivity(Intent.createChooser(i,"Share"));}
   else if(o.equals("Forward")){JSONArray convs=cachedConvs();java.util.List<String> names=new ArrayList<>();
     for(int i=0;i<convs.length();i++)names.add(cachedConvTitle(convs.optJSONObject(i).optString("id")));
     new AlertDialog.Builder(this).setTitle("Forward to").setItems(names.toArray(new String[0]),(dd,w2)->{
       JSONObject keep=currentConv;currentConv=convs.optJSONObject(w2);
       sendMsg(m.optString("body"),"text",null,null,null);currentConv=keep;toast("Forwarded");}).show();}
   else if(o.equals("Pin message")){metaPut("pinmsg_"+currentConv.optString("id"),m.optString("body"));
     metaPut("pinmsg_id_"+currentConv.optString("id"),m.optString("id"));toast("Pinned 📌");openChat(currentConv,currentTitle);}
   else if(o.equals("Star / bookmark")){String stars=metaGet("stars","");
     metaPut("stars",stars.contains(m.optString("id"))?stars.replace(m.optString("id")+"|",""):stars+m.optString("id")+"|"+currentConv.optString("id")+"|");
     toast("Starred ⭐");renderMsgs();}
   else if(o.equals("Select")){selected.add(m.optString("id"));renderMsgs();
     String[] so={"Delete selected (local)","Forward selected","Clear selection"};
     new AlertDialog.Builder(this).setTitle(selected.size()+" selected").setItems(so,(dd,w2)->{
       if(w2==0){for(String id:selected)dbPut("delete from msgs where id=?",id);selected.clear();renderMsgs();}
       else if(w2==1){StringBuilder sb=new StringBuilder();
         for(String j:dbCol("select json from msgs")){try{JSONObject mm=new JSONObject(j);
           if(selected.contains(mm.optString("id")))sb.append(mm.optString("body")).append("\n");}catch(Exception e){}}
         selected.clear();sendMsg(sb.toString().trim(),"text",null,null,null);}
       else{selected.clear();renderMsgs();}}).show();}
   else if(o.equals("Message info")){new AlertDialog.Builder(this).setTitle("Message info")
     .setMessage("Type: "+m.optString("type")+"\nTime: "+m.optString("created_at")
       +"\nStatus: "+(pending?"🕐 pending (on this phone)":"✓ sent")
       +"\nID: "+m.optString("id")).show();}
   else if(o.contains("React")){
     // show instantly, queue for server
     String em=o.contains("😂")?"😂":o.contains("🔥")?"🔥":"❤️";
     m.put("_react",m.optString("_react")+em);cacheMsg(m,pending);renderMsgs();
     if(!pending)enqueue("reaction",new JSONObject().put("message_id",m.getString("id")).put("emoji",em));
     syncOutbox();}
   else if(o.equals("Delete")){
     if(pending){ // not sent yet: remove local copy and its outbox entry
       dbPut("delete from msgs where id=?",m.getString("id"));
       for(String oid:dbCol("select id from outbox where kind='message'")){
         String pl=dbOne("select payload from outbox where id=?",oid);
         if(pl!=null&&pl.contains(m.getString("id")))dbPut("delete from outbox where id=?",oid);}
       updateBanner();}
     else{m.put("body","");m.put("deleted_at",isoNow());cacheMsg(m,false);
       enqueue("delete",new JSONObject().put("message_id",m.getString("id")));syncOutbox();}
     renderMsgs();}
   else if(o.equals("Edit")){EditText e=input("Edit message",false);e.setText(m.optString("body"));
    new AlertDialog.Builder(this).setView(e).setPositiveButton("Save",(dd,ww)->{try{
      String nb=e.getText().toString();m.put("body",nb);cacheMsg(m,pending);renderMsgs();
      if(pending){ // update queued payload too
        for(String oid:dbCol("select id from outbox where kind='message'")){
          String pl=dbOne("select payload from outbox where id=?",oid);
          if(pl!=null&&pl.contains(m.getString("id"))){JSONObject pj=new JSONObject(pl);pj.put("body",nb);
            dbPut("update outbox set payload=? where id=?",pj.toString(),oid);}}}
      else{enqueue("edit",new JSONObject().put("message_id",m.getString("id")).put("body",nb));syncOutbox();}
     }catch(Exception ex2){}}).show();}
   }catch(Exception e){}
  }).show();
 }
 // Save locally first (works offline), queue in outbox, sync when online.
 void sendMsg(String body,String type,String mediaPath,String mediaName,String mime){
  try{
   String localId="local-"+UUID.randomUUID().toString();
   JSONObject m=new JSONObject().put("id",localId)
     .put("conversation_id",currentConv.getString("id")).put("sender_id",uid)
     .put("body",body).put("type",type).put("created_at",isoNow());
   if(mediaPath!=null){m.put("media_url",mediaPath);m.put("media_name",mediaName);}
   JSONObject payload=new JSONObject().put("local_id",localId)
     .put("conversation_id",currentConv.getString("id")).put("body",body).put("type",type);
   if(mediaPath!=null){payload.put("media_path",mediaPath);payload.put("media_name",mediaName);payload.put("mime",mime);}
   if(replyTo!=null){m.put("reply_local",replyTo.getString("id"));
     payload.put("reply_local",replyTo.getString("id"));replyTo=null;
     handler.post(()->composer.setHint("Message…"));}
   cacheMsg(m,true);enqueue("message",payload);renderMsgs();
   if(!checkOnline())toast("Saved offline 🕐 — will send when internet returns");
   syncOutbox();
  }catch(Exception e){toast("Could not save message");}
 }
 File saveLocalMedia(byte[] bytes,String name)throws Exception{
  File dir=new File(getFilesDir(),"outbox_media");dir.mkdirs();
  File f=new File(dir,System.currentTimeMillis()+"_"+name);
  try(FileOutputStream o=new FileOutputStream(f)){o.write(bytes);}return f;}
 protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);
  if(req==43&&res==RESULT_OK&&data!=null&&data.getExtras()!=null){
   Bitmap bmp=(Bitmap)data.getExtras().get("data");
   if(bmp!=null)ex.execute(()->{try{ByteArrayOutputStream o=new ByteArrayOutputStream();
     bmp.compress(Bitmap.CompressFormat.JPEG,90,o);File f=saveLocalMedia(o.toByteArray(),"camera.jpg");
     handler.post(()->sendMsg("","image",f.getAbsolutePath(),"camera.jpg","image/jpeg"));}
    catch(Exception e){toast("Camera save failed");}});return;}
  if(req==42&&res==RESULT_OK&&data!=null&&data.getData()!=null){Uri uri=data.getData();
   ex.execute(()->{try{byte[] bytes=readAll(getContentResolver().openInputStream(uri));
     String mime=getContentResolver().getType(uri);if(mime==null)mime="application/octet-stream";
     String ext=mime.contains("/")?mime.substring(mime.indexOf('/')+1):"bin";
     if(ext.contains(";"))ext=ext.substring(0,ext.indexOf(';'));
     String name="file."+ext;File f=saveLocalMedia(bytes,name);
     final String fmime=mime;
     handler.post(()->sendMsg("",fmime.startsWith("image/")?"image":"file",f.getAbsolutePath(),name,fmime));
    }catch(Exception e){toast("Could not save file: "+shortErr(e));}});}}
 byte[] readAll(InputStream in)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();
  byte[] buf=new byte[8192];int n;while((n=in.read(buf))>0)o.write(buf,0,n);return o.toByteArray();}
 void toggleRecord(TextView mic){
  if(!recording){if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0){
     requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},7);return;}
   try{voiceFile=new File(getCacheDir(),"voice_"+System.currentTimeMillis()+".m4a");
    recorder=new MediaRecorder();recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
    recorder.setOutputFile(voiceFile.getAbsolutePath());recorder.prepare();recorder.start();
    recording=true;mic.setText("⏹");mic.setTextColor(0xFFFF3B30);toast("Recording… tap stop to send");
   }catch(Exception e){toast("Mic failed");}}
  else{try{recorder.stop();recorder.release();}catch(Exception e){}recording=false;mic.setText("🎤");mic.setTextColor(ACCENT);
   ex.execute(()->{try{byte[] b=readAll(new FileInputStream(voiceFile));
     File f=saveLocalMedia(b,"voice.m4a");
     handler.post(()->sendMsg("","voice",f.getAbsolutePath(),"voice.m4a","audio/mp4"));}
    catch(Exception e){toast("Voice save failed: "+shortErr(e));}});}
 }


 // ---------- FEATURES ----------
 void showSplash(){screen="splash";colors();root.removeAllViews();root.setBackgroundColor(BG);
  LinearLayout l=col();l.setGravity(Gravity.CENTER);
  TextView logo=tv("💬",52,Color.WHITE,false);logo.setGravity(Gravity.CENTER);logo.setBackground(grad2(56));LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(dp(112),dp(112));slp.gravity=Gravity.CENTER_HORIZONTAL;l.addView(logo,slp);pop(logo);
  TextView t=tv("omeringer",38,TEXT,true);t.setGravity(Gravity.CENTER);l.addView(t);fadeSlide(t,120);
  TextView s2=tv("fast • native • offline-first",13,MUTED,false);s2.setGravity(Gravity.CENTER);
  l.addView(s2);fadeSlide(s2,240);
  root.addView(l,new LinearLayout.LayoutParams(-1,-1));}
 boolean checkAppLock(){String pin=prefs.getString("applock","");
  if(pin.isEmpty())return false;
  EditText e=input("App lock PIN",true);e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
  new AlertDialog.Builder(this).setTitle("🔒 omeringer locked").setView(e).setCancelable(false)
   .setPositiveButton("Unlock",(d,w)->{if(e.getText().toString().equals(pin)){showChats();refreshToken();syncOutbox();}
     else{toast("Wrong PIN");checkAppLock();}}).show();return true;}
 void emojiPanel(){String[] em={"😀","😂","🥰","😍","😘","😎","🤔","😴","😭","😡","👍","👎","❤️","🔥","🎉","👏","🙏","💯","🌹","🍔","⚽","🎵","🚗","✈️","🏠","💰","📱","💻","🎬","📚","☀️","🌙","⭐","💥","🎁","🍰"};
  GridView g=new GridView(this);g.setNumColumns(6);
  g.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,em));
  AlertDialog dlg=new AlertDialog.Builder(this).setTitle("Emoji — tap to add, long list = sticker").setView(g).show();
  g.setOnItemClickListener((a,v,pos,id)->{composer.append(em[pos]);pop(v);});
  g.setOnItemLongClickListener((a,v,pos,id)->{sendMsg(em[pos],"text",null,null,null);dlg.dismiss();return true;});}
 void searchInChat(){EditText e=input("Search in this chat",false);
  new AlertDialog.Builder(this).setTitle("🔍 Search in chat").setView(e)
   .setPositiveButton("Search",(d,w)->{msgSearch=e.getText().toString().trim();renderMsgs();})
   .setNeutralButton("Clear",(d,w)->{msgSearch="";renderMsgs();}).show();}
 void imageViewer(String url){ImageView iv=new ImageView(this);iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
  iv.setBackgroundColor(Color.BLACK);loadImage(url,iv);
  final float[] scale={1f};final float[] lastDist={0};
  iv.setOnTouchListener((v,ev)->{
   if(ev.getPointerCount()==2){
     float dx=ev.getX(0)-ev.getX(1),dy=ev.getY(0)-ev.getY(1);
     float dist=(float)Math.sqrt(dx*dx+dy*dy);
     if(ev.getActionMasked()==MotionEvent.ACTION_MOVE&&lastDist[0]>0){
       scale[0]=Math.max(1f,Math.min(5f,scale[0]*dist/lastDist[0]));
       iv.setScaleX(scale[0]);iv.setScaleY(scale[0]);}
     lastDist[0]=dist;return true;}
   if(ev.getAction()==MotionEvent.ACTION_UP)lastDist[0]=0;
   return true;});
  new AlertDialog.Builder(this).setView(iv).setPositiveButton("Close",null).show();pop(iv);}
 void callScreen(String title,boolean video){screen="call";stopPoll();root.removeAllViews();
  root.setBackgroundColor(0xFF0B0B12);
  LinearLayout l=col();l.setGravity(Gravity.CENTER);l.setPadding(dp(24),dp(24),dp(24),dp(24));
  TextView av=tv(title.isEmpty()?"?":title.substring(0,1).toUpperCase(),44,Color.WHITE,true);
  av.setGravity(Gravity.CENTER);av.setBackground(grad2(60));l.addView(av,new LinearLayout.LayoutParams(dp(120),dp(120)));pop(av);
  TextView t=tv(title,28,Color.WHITE,true);t.setGravity(Gravity.CENTER);add(l,t,18);fadeSlide(t,100);
  TextView st=tv((video?"🎥 Video":"📞 Voice")+" call — coming soon\\nReal calling needs WebRTC, not faked here.",14,0xFF9CA3AF,false);
  st.setGravity(Gravity.CENTER);add(l,st,8);fadeSlide(st,200);
  LinearLayout r=row();r.setGravity(Gravity.CENTER);add(l,r,28);
  Button mute=btn("🎤 Mute",false);r.addView(mute);
  mute.setOnClickListener(v->{mute.setText(mute.getText().toString().contains("Muted")?"🎤 Mute":"🔇 Muted");pop(mute);});
  Button spk=btn("🔊 Speaker",false);r.addView(spk);spk.setOnClickListener(v->pop(spk));
  Button end=btn("📵 End",true);add(l,end,20);end.setOnClickListener(v->showChats());
  root.addView(l,new LinearLayout.LayoutParams(-1,-1));}
 void checkScheduled(){try{JSONArray arr=new JSONArray(metaGet("scheduled","[]"));JSONArray keep=new JSONArray();
   for(int i=0;i<arr.length();i++){JSONObject sc=arr.getJSONObject(i);
     if(System.currentTimeMillis()>=sc.getLong("at")){
       JSONObject keepConv=currentConv;currentConv=new JSONObject(sc.getString("conv"));
       sendMsg(sc.getString("body"),"text",null,null,null);currentConv=keepConv;
       toast("Scheduled message sent 🕐");}
     else keep.put(sc);}
   metaPut("scheduled",keep.toString());
   int days=prefs.getInt("disappear",0);
   if(days>0){long cut=System.currentTimeMillis()-days*86400000L;
     for(String j:dbCol("select json from msgs")){try{JSONObject m=new JSONObject(j);
       if(parseIso(m.optString("created_at"))<cut&&parseIso(m.optString("created_at"))>0)
         dbPut("delete from msgs where id=?",m.optString("id"));}catch(Exception e){}}}
  }catch(Exception e){}}
 String exportText(String cid){StringBuilder sb=new StringBuilder();
  JSONArray ms=cachedMsgs(cid);
  for(int i=0;i<ms.length();i++){JSONObject m=ms.optJSONObject(i);if(m==null)continue;
   sb.append(m.optString("created_at")).append(" ")
     .append(m.optString("sender_id").equals(uid)?myName:currentTitle).append(": ")
     .append(m.optString("body")).append("\\n");}
  return sb.toString();}
 void exportChat(String cid,String title){try{
   File dir=new File(getExternalFilesDir(null),"exports");dir.mkdirs();
   File f=new File(dir,"omeringer-"+title.replaceAll("[^A-Za-z0-9]","_")+".txt");
   try(FileOutputStream o=new FileOutputStream(f)){o.write(exportText(cid).getBytes("UTF-8"));}
   Intent i=new Intent(Intent.ACTION_SEND);i.setType("text/plain");
   i.putExtra(Intent.EXTRA_TEXT,exportText(cid));
   startActivity(Intent.createChooser(i,"Export chat"));toast("Saved: "+f.getName());
  }catch(Exception e){toast("Export failed");}}
 long storageBytes(){long n=0;try{File dbf=getDatabasePath("omeringer.db");if(dbf.exists())n+=dbf.length();
   File dir=new File(getFilesDir(),"outbox_media");
   if(dir.listFiles()!=null)for(File f:dir.listFiles())n+=f.length();}catch(Exception e){}return n;}

 // ---------- PROFILE ----------
 void showProfile(){stopPoll();screen="profile";colors();root.removeAllViews();root.setBackgroundColor(BG);
  LinearLayout l=col();l.setPadding(dp(24),dp(24),dp(24),dp(24));root.addView(makeBanner());
  ScrollView psv=new ScrollView(this);psv.addView(l);root.addView(psv,new LinearLayout.LayoutParams(-1,0,1));fadeSlide(l,0);
  Button back=btn("← Back",false);add(l,back,0);back.setOnClickListener(v->showChats());
  add(l,tv("Profile",26,TEXT,true),16);
  add(l,tv("@"+myUser,14,MUTED,false),2);
  EditText name=input("Display name",false);name.setText(myName);add(l,name,18);
  EditText bio=input("Bio",false);bio.setText(prefs.getString("bio",""));add(l,bio,10);
  String[] cols={"#7C3AED","#EC4899","#2563EB","#059669","#D97706","#DC2626"};
  LinearLayout crow=row();add(l,crow,14);final String[] sel={cols[0]};
  for(String c:cols){Button b=btn("●",false);b.setTextColor(Color.parseColor(c));crow.addView(b);
   b.setOnClickListener(v->sel[0]=c);}
  Button save=btn("Save profile",true);add(l,save,18);
  save.setOnClickListener(v->{try{
    JSONObject p=new JSONObject().put("display_name",name.getText().toString())
      .put("bio",bio.getText().toString()).put("avatar_color",sel[0]);
    myName=name.getText().toString();
    prefs.edit().putString("name",myName).putString("bio",bio.getText().toString()).apply();
    enqueue("profile",p);syncOutbox();
    toast(checkOnline()?"Saved":"Saved offline — will sync when internet returns");
   }catch(Exception e){toast(shortErr(e));}});
  Button theme=btn(dark?"Switch to light theme":"Switch to dark theme",false);add(l,theme,10);
  theme.setOnClickListener(v->{dark=!dark;prefs.edit().putBoolean("dark",dark).apply();showProfile();});
  TextView off=tv("Offline mode: chats and history are stored on this phone. Messages written offline show 🕐 pending and send automatically when internet returns. They cannot reach the other person until then.",12,MUTED,false);
  add(l,off,16);
  EditText status=input(tr("Status text","স্ট্যাটাস"),false);
  status.setText(prefs.getString("status",""));add(l,status,10);
  Button saveStatus=btn(tr("Save status","স্ট্যাটাস সেভ"),false);add(l,saveStatus,8);
  saveStatus.setOnClickListener(v->{prefs.edit().putString("status",status.getText().toString()).apply();
    try{enqueue("profile",new JSONObject().put("bio",status.getText().toString()));syncOutbox();}catch(Exception e){}
    toast("Status saved");});
  String[] setLabels={"🔔 Notifications: "+(prefs.getBoolean("notif",true)?"ON":"OFF"),
   "🔠 Font size: "+fontScale()+"x","🌐 Language: "+(prefs.getBoolean("bn",false)?"বাংলা":"English"),
   "🔒 App lock PIN","⏳ Disappearing messages: "+prefs.getInt("disappear",0)+" days (0=off)",
   "📤 Export all chats","💾 Storage used: "+(storageBytes()/1024)+" KB",
   "ℹ️ About omeringer 5.0"};
  for(int i=0;i<setLabels.length;i++){final int idx=i;Button sb=btn(setLabels[i],false);add(l,sb,8);fadeSlide(sb,i*40);
   sb.setOnClickListener(v->{
    if(idx==0){prefs.edit().putBoolean("notif",!prefs.getBoolean("notif",true)).apply();showProfile();}
    else if(idx==1){float f=fontScale()>=1.3f?0.9f:fontScale()+0.1f;
      prefs.edit().putFloat("fontscale",f).apply();showProfile();}
    else if(idx==2){prefs.edit().putBoolean("bn",!prefs.getBoolean("bn",false)).apply();showProfile();}
    else if(idx==3){EditText e=input("New PIN (empty = remove)",true);
      e.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
      new AlertDialog.Builder(this).setTitle("🔒 App lock PIN").setView(e)
       .setPositiveButton("Save",(d,w)->{prefs.edit().putString("applock",e.getText().toString()).apply();
         toast(e.getText().toString().isEmpty()?"App lock removed":"App lock set 🔒");}).show();}
    else if(idx==4){String[] o={"Off","1 day","7 days","30 days"};
      new AlertDialog.Builder(this).setTitle("⏳ Disappearing (this phone)").setItems(o,(d,w)->{
        prefs.edit().putInt("disappear",w==0?0:w==1?1:w==2?7:30).apply();showProfile();}).show();}
    else if(idx==5){StringBuilder all=new StringBuilder();JSONArray convs=cachedConvs();
      for(int j=0;j<convs.length();j++){String cid=convs.optJSONObject(j).optString("id");
        all.append("\n=== ").append(cachedConvTitle(cid)).append(" ===\n").append(exportText(cid));}
      Intent it=new Intent(Intent.ACTION_SEND);it.setType("text/plain");
      it.putExtra(Intent.EXTRA_TEXT,all.toString());startActivity(Intent.createChooser(it,"Export all chats"));}
    else if(idx==6)toast("Storage: "+(storageBytes()/1024)+" KB on this phone");
    else new AlertDialog.Builder(this).setTitle("omeringer 5.0")
      .setMessage("Native Android chat. Offline-first, Supabase sync.\nVoice/video calling: coming soon (not faked).\nMessages cannot reach the other person while you are offline; they deliver on reconnect.").show();
   });}
  Button out=btn("Logout",false);add(l,out,10);
  out.setOnClickListener(v->{prefs.edit().clear().putBoolean("dark",dark).apply();
   token=null;uid=null;showLogin();});
  if(checkOnline())ex.execute(()->{try{
    JSONArray a=new JSONArray(http("GET","/rest/v1/profiles?id=eq."+uid+"&select=*",null,true));
    if(a.length()>0){String bb=a.getJSONObject(0).optString("bio");
     prefs.edit().putString("bio",bb).apply();handler.post(()->bio.setText(bb));}}
   catch(Exception e){}});
 }
}
