package com.leowood.gmsfastpairdiagnostics;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
public class PiaggioHook implements IXposedHookLoadPackage {
 public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) throws Throwable {
  if (!p.packageName.equals("it.piaggio.app")) return;
  ClassLoader l=p.classLoader;
  installTripDiagnostics(l);
  XposedHelpers.findAndHookMethod("com.piaggio.bike.data.service.VehicleService",l,"onTaskRemoved",android.content.Intent.class,new XC_MethodHook(){
   protected void beforeHookedMethod(MethodHookParam p){
    android.app.Service service=(android.app.Service)p.thisObject;
    android.app.ActivityManager manager=(android.app.ActivityManager)service.getSystemService(android.content.Context.ACTIVITY_SERVICE);
    if(manager==null)return;
    for(android.app.ActivityManager.AppTask task:manager.getAppTasks()){
     android.app.ActivityManager.RecentTaskInfo info=task.getTaskInfo();
     android.content.ComponentName component=info.baseIntent==null?null:info.baseIntent.getComponent();
     if(info.id>=0 && component!=null && "it.piaggio.app".equals(component.getPackageName())){
      XposedBridge.log("[PiaggioFix] ignored stale task removal: live task="+info.id);
      p.setResult(null);
      return;
     }
    }
    XposedBridge.log("[PiaggioFix] no live task: original task removal and self-kill allowed");
   }
  });
  XposedHelpers.findAndHookMethod("com.piaggio.bike.data.DataManager",l,"isChineseUser",XC_MethodReplacement.returnConstant(false));
  XposedHelpers.findAndHookMethod("com.piaggio.bike.ui.findmybike.FindMyBikeFragment",l,"setupMap","com.google.android.gms.maps.model.LatLng",new XC_MethodHook(){
   protected void beforeHookedMethod(MethodHookParam p) {
    Object v=p.args[0]; if(v==null)return;
    double a=XposedHelpers.getDoubleField(v,"latitude"),b=XposedHelpers.getDoubleField(v,"longitude");
    if(!FindHubMapHook.isGcj02Region(a,b))return;
    FindHubMapHook.Coordinate c=FindHubMapHook.wgs84ToGcj02(a,b);
    p.args[0]=XposedHelpers.newInstance(v.getClass(),c.latitude,c.longitude);
    XposedBridge.log("[PiaggioFix] parking marker corrected");
   }
  });
  Class<?> home=XposedHelpers.findClass("com.piaggio.bike.ui.home.HomeFragment",l);
  XposedBridge.hookAllMethods(home,"addFindMyBikeWidget",new XC_MethodHook(){
   protected void afterHookedMethod(MethodHookParam p){
    android.view.ViewGroup g=(android.view.ViewGroup)p.args[1];
    if(g.getChildCount()>0)g.getChildAt(g.getChildCount()-1).setTag("piaggio_parking_card");
   }
  });
  XposedBridge.hookAllMethods(home,"addWidgets",new XC_MethodHook(){
   protected void afterHookedMethod(MethodHookParam p){
    Object binding=XposedHelpers.callMethod(p.thisObject,"getViewBinding");
    android.view.ViewGroup container=(android.view.ViewGroup)XposedHelpers.getObjectField(binding,"mainContainer");
    for(int i=0;i<container.getChildCount();i++)if("piaggio_parking_card".equals(container.getChildAt(i).getTag()))return;
    Object prefs=XposedHelpers.getStaticObjectField(XposedHelpers.findClass("com.piaggio.bike.data.preferences.PersistentPreferences",l),"INSTANCE");
    if(((Number)XposedHelpers.callMethod(prefs,"getLastPositionTimeMillis")).longValue()<=0)return;
    XposedHelpers.callMethod(p.thisObject,"addFindMyBikeWidget",android.view.LayoutInflater.from(container.getContext()),container);
    XposedBridge.log("[PiaggioFix] restored parking card after home refresh");
   }
  });
  Class<?> trip=XposedHelpers.findClass("com.piaggio.bike.ui.vehicle.statistics.tabs.activities.trip.TripDetailFragment",l);
  for(String tripPage:new String[]{"TripFragment","TripDetailFragment"}) {
  XposedBridge.hookAllMethods(XposedHelpers.findClass("com.piaggio.bike.ui.vehicle.statistics.tabs.activities.trip."+tripPage,l),"drawMapPolyline",new XC_MethodHook(){
   protected void beforeHookedMethod(MethodHookParam p){
    Object original=p.args[0];
    Object copy=XposedHelpers.newInstance(original.getClass());
    java.util.List<?> points=(java.util.List<?>)XposedHelpers.callMethod(original,"getPoints");
    Object bounds=XposedHelpers.callStaticMethod(XposedHelpers.findClass("com.google.android.gms.maps.model.LatLngBounds",l),"builder");
    for(Object point:points){Object converted=convert(point); XposedHelpers.callMethod(copy,"add",converted); XposedHelpers.callMethod(bounds,"include",converted);}
    for(String name:new String[]{"Width","Color","Geodesic","Visible","ZIndex","Clickable","JointType","Pattern","StartCap","EndCap"}){
     try{Object value=XposedHelpers.callMethod(original,(name.equals("Geodesic")||name.equals("Visible")||name.equals("Clickable")?"is":"get")+name); XposedHelpers.callMethod(copy,Character.toLowerCase(name.charAt(0))+name.substring(1),value);}catch(Throwable ignored){}
    }
    p.args[0]=copy;
    if(!points.isEmpty())p.args[1]=XposedHelpers.callMethod(bounds,"build");
    XposedBridge.log("[PiaggioFix] trip polyline corrected points="+points.size());
   }
  });
  }
  XposedBridge.hookAllMethods(trip,"moveMapMarker",new XC_MethodHook(){
   protected void beforeHookedMethod(MethodHookParam p){
    Object options=p.args[0]; Object point=XposedHelpers.callMethod(options,"getPosition");



    p.setObjectExtra("originalPosition",point);
    XposedHelpers.callMethod(options,"position",convert(point));
   }
   protected void afterHookedMethod(MethodHookParam p){Object point=p.getObjectExtra("originalPosition"); if(point!=null)XposedHelpers.callMethod(p.args[0],"position",point);}
  });
  FindHubMapHook.install(l,p.processName);
  XposedBridge.log("[PiaggioFix] installed region=false, map correction and trip diagnostics");
  }
  private static final Object DIAG_LOCK=new Object();
  private static final long DIAG_MAX_BYTES=131072L;

  private static void installTripDiagnostics(ClassLoader loader){
   try{
    Class<?> manager=XposedHelpers.findClass("com.piaggio.bike.data.DataManager",loader);
    XposedBridge.hookAllMethods(manager,"onDisconnect",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      diag("vehicle.disconnect",eventName(param.args.length>0?param.args[0]:null));
     }
    });
   }catch(Throwable t){hookError("DataManager.onDisconnect",t);}
   try{
    Class<?> manager=XposedHelpers.findClass("com.piaggio.bike.data.DataManager",loader);
    XposedBridge.hookAllMethods(manager,"onConnected",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      diag("vehicle.connected",eventName(param.args.length>0?param.args[0]:null));
     }
    });
   }catch(Throwable t){hookError("DataManager.onConnected",t);}
   try{
    Class<?> manager=XposedHelpers.findClass("com.piaggio.bike.data.DataManager",loader);
    XposedBridge.hookAllMethods(manager,"onIgnitionStatusChange",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      Object value=param.args.length>0?XposedHelpers.callMethod(param.args[0],"getOn"):null;
      diag("vehicle.ignition","on="+value);
     }
    });
   }catch(Throwable t){hookError("DataManager.onIgnitionStatusChange",t);}
   try{
    Class<?> base=XposedHelpers.findClass("com.piaggio.bike.data.vehicle.BaseVehicleDataManager",loader);
    XposedBridge.hookAllMethods(base,"onDisconnected$app_piaggioRelease",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      Object trip=XposedHelpers.getObjectField(param.thisObject,"mCurrentTripActivity");
      diag(trip!=null?"trip.finish":"trip.disconnect.no-active","hadActiveTrip="+(trip!=null));
     }
    });
   }catch(Throwable t){hookError("BaseVehicleDataManager.onDisconnected",t);}
   try{
    Class<?> base=XposedHelpers.findClass("com.piaggio.bike.data.vehicle.BaseVehicleDataManager",loader);
    XposedBridge.hookAllMethods(base,"onConnected$app_piaggioRelease",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      Object trip=XposedHelpers.getObjectField(param.thisObject,"mCurrentTripActivity");
      diag(trip==null?"trip.start":"trip.connected.existing","hadActiveTrip="+(trip!=null));
     }
    });
   }catch(Throwable t){hookError("BaseVehicleDataManager.onConnected",t);}
   try{
    Class<?> pmp3=XposedHelpers.findClass("com.piaggio.bike.data.vehicle.PMP3DashboardConnector",loader);
    XposedBridge.hookAllMethods(pmp3,"onDisconnected",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      boolean byUser=XposedHelpers.getBooleanField(param.thisObject,"disconnectByUser");
      int attempts=XposedHelpers.getIntField(param.thisObject,"reconnectionAttempts");
      boolean connecting=XposedHelpers.getBooleanField(param.thisObject,"isAlreadyConnecting");
      diag("pmp3.disconnect","byUser="+byUser+" attempts="+attempts+" connecting="+connecting);
     }
    });
    XposedBridge.hookAllMethods(pmp3,"onConnectionTimeout",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("pmp3.connection-timeout","");}
    });
    XposedBridge.hookAllMethods(pmp3,"onAuthenticationTimeout",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("pmp3.authentication-timeout","");}
    });
   }catch(Throwable t){hookError("PMP3 disconnect diagnostics",t);}
   installGattDiagnostics(loader);
   diag("diagnostics.installed","module=1.7");
  }

  private static void installGattDiagnostics(ClassLoader loader){
   try{
    Class<?> callback=XposedHelpers.findClass("com.hella.pmp3lib.BLE$17",loader);
    XposedHelpers.findAndHookMethod(callback,"onConnectionStateChange",android.bluetooth.BluetoothGatt.class,int.class,int.class,new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){
      int status=(Integer)param.args[1];
      int newState=(Integer)param.args[2];
      diag("gatt.state","gatt="+gattId(param.args[0])+" status="+status+" statusHex=0x"+Integer.toHexString(status)+" newState="+newState+" state="+connectionStateName(newState));
     }
    });
   }catch(Throwable t){hookError("BLE.17.onConnectionStateChange",t);}
   try{
    final Class<?> ble=XposedHelpers.findClass("com.hella.pmp3lib.BLE",loader);
    XposedBridge.hookAllMethods(ble,"onConnected",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("ble.connected",bleState(param.thisObject));}
    });
    XposedBridge.hookAllMethods(ble,"onDisconnected",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("ble.disconnected",bleState(param.thisObject));}
    });
    XposedBridge.hookAllMethods(ble,"onConnectionTimeout",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("ble.connection-timeout",bleState(param.thisObject));}
    });
   }catch(Throwable t){hookError("BLE connection lifecycle",t);}
   try{
    XposedBridge.hookAllMethods(android.bluetooth.BluetoothGatt.class,"disconnect",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("gatt.disconnect","gatt="+gattId(param.thisObject)+" caller="+callerSummary());}
    });
   }catch(Throwable t){hookError("BluetoothGatt.disconnect",t);}
   try{
    XposedBridge.hookAllMethods(android.bluetooth.BluetoothGatt.class,"close",new XC_MethodHook(){
     protected void beforeHookedMethod(MethodHookParam param){diag("gatt.close","gatt="+gattId(param.thisObject)+" caller="+callerSummary());}
    });
   }catch(Throwable t){hookError("BluetoothGatt.close",t);}
  }

  private static String bleState(Object ble){
   return "session="+XposedHelpers.getStaticIntField(ble.getClass(),"connectionSessionNum")
    +" retry="+XposedHelpers.getIntField(ble,"retryConnectAttempt")
    +" lastConnecting="+XposedHelpers.getBooleanField(ble,"isLastStateConnecting");
  }

  private static String gattId(Object gatt){
   return gatt==null?"null":Integer.toHexString(System.identityHashCode(gatt));
  }

  private static String connectionStateName(int state){
   switch(state){
    case android.bluetooth.BluetoothProfile.STATE_DISCONNECTED:return "DISCONNECTED";
    case android.bluetooth.BluetoothProfile.STATE_CONNECTING:return "CONNECTING";
    case android.bluetooth.BluetoothProfile.STATE_CONNECTED:return "CONNECTED";
    case android.bluetooth.BluetoothProfile.STATE_DISCONNECTING:return "DISCONNECTING";
    default:return "UNKNOWN";
   }
  }

  private static String callerSummary(){
   StringBuilder result=new StringBuilder();
   for(java.lang.StackTraceElement frame:Thread.currentThread().getStackTrace()){
    String className=frame.getClassName();
    if(!className.startsWith("com.hella.pmp3lib.")&&!className.startsWith("com.piaggio.bike."))continue;
    if(result.length()>0)result.append(" <- ");
    result.append(className).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
    if(result.length()>=320)break;
   }
   return result.length()==0?"unknown":result.toString();
  }

  private static String eventName(Object event){
   if(event==null)return "event=null";
   Class<?> type=event.getClass();
   Class<?> parent=type.getEnclosingClass();
   return "event="+(parent==null?type.getSimpleName():parent.getSimpleName()+"."+type.getSimpleName());
  }

  private static void hookError(String name,Throwable error){
   XposedBridge.log("[PiaggioTripDiag] hook failed: "+name+" - "+error);
  }

  private static void diag(String event,String detail){
   try{
    android.content.Context app=android.app.AndroidAppHelper.currentApplication();
    String time=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",java.util.Locale.US).format(new java.util.Date());
    String line="[PiaggioTripDiag] "+time+" "+event+" pid="+android.os.Process.myPid()+" elapsedMs="+android.os.SystemClock.elapsedRealtime()+" thread="+Thread.currentThread().getName()+" "+deviceSnapshot(app)+(detail==null||detail.length()==0?"":" "+detail);
    XposedBridge.log(line);
    synchronized(DIAG_LOCK){appendDiagnostic(app,line);}
   }catch(Throwable t){XposedBridge.log("[PiaggioTripDiag] logging failed: "+t);}
  }

  private static String deviceSnapshot(android.content.Context app){
   if(app==null)return "context=null";
   String screen="unknown";
   String bluetooth="unknown";
   String gatt="unknown";
   try{
    android.os.PowerManager power=(android.os.PowerManager)app.getSystemService(android.content.Context.POWER_SERVICE);
    screen=power!=null&&power.isInteractive()?"on":"off";
   }catch(Throwable ignored){}
   try{
    android.bluetooth.BluetoothAdapter adapter=android.bluetooth.BluetoothAdapter.getDefaultAdapter();
    bluetooth=adapter==null?"absent":bluetoothState(adapter.getState());
    if(adapter!=null&&adapter.isEnabled()){
     android.bluetooth.BluetoothManager manager=(android.bluetooth.BluetoothManager)app.getSystemService(android.content.Context.BLUETOOTH_SERVICE);
     gatt=String.valueOf(manager.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT).size());
    }
   }catch(Throwable t){gatt="unavailable";}
   return "screen="+screen+" bt="+bluetooth+" gatt="+gatt;
  }

  private static String bluetoothState(int state){
   switch(state){
    case android.bluetooth.BluetoothAdapter.STATE_OFF:return "OFF";
    case android.bluetooth.BluetoothAdapter.STATE_TURNING_ON:return "TURNING_ON";
    case android.bluetooth.BluetoothAdapter.STATE_ON:return "ON";
    case android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF:return "TURNING_OFF";
    default:return String.valueOf(state);
   }
  }

  private static void appendDiagnostic(android.content.Context app,String line){
   if(app==null)return;
   try{
    java.io.File file=new java.io.File(app.getFilesDir(),"piaggio-trip-diagnostics.log");
    if(file.length()>DIAG_MAX_BYTES){
     java.io.File old=new java.io.File(app.getFilesDir(),"piaggio-trip-diagnostics.old.log");
     if(old.exists())old.delete();
     file.renameTo(old);
    }
    java.io.FileOutputStream output=new java.io.FileOutputStream(file,true);
    try{output.write((line+"\n").getBytes("UTF-8"));output.flush();}finally{output.close();}
   }catch(Throwable ignored){}
  }

  private static Object convert(Object point){
  double a=XposedHelpers.getDoubleField(point,"latitude"),b=XposedHelpers.getDoubleField(point,"longitude");
  if(!FindHubMapHook.isGcj02Region(a,b))return point;
  FindHubMapHook.Coordinate c=FindHubMapHook.wgs84ToGcj02(a,b);
  return XposedHelpers.newInstance(point.getClass(),c.latitude,c.longitude);
 }}





