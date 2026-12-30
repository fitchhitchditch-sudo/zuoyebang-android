-repackageclasses ''
-allowaccessmodification
-overloadaggressively

-keep public class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-keep public class * extends android.appwidget.AppWidgetProvider {
    public <init>();
    public void on*(...);
}
-keep public class * extends android.content.BroadcastReceiver { public <init>(); }
-keep public class * extends android.app.Activity { public <init>(); }
-keep public class * extends android.app.Service { public <init>(); }
-keep public class * extends android.content.ContentProvider { public <init>(); }
-keep public class * extends android.app.Application { public <init>(); }

-dontwarn android.**