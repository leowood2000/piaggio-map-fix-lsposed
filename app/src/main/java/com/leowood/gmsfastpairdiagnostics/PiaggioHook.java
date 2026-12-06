package com.leowood.gmsfastpairdiagnostics;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
public class PiaggioHook implements IXposedHookLoadPackage {
 public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) throws Throwable {
  if (!p.packageName.equals("it.piaggio.app")) return;
  ClassLoader l=p.classLoader;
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
  FindHubMapHook.install(l,p.processName);
  XposedBridge.log("[PiaggioFix] installed region=false and map correction");
 }
}



