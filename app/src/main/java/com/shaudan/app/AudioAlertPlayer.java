package com.shaudan.app;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AudioAlertPlayer {

    private static final long VIBRATION_STOP_MS = 10_000;
    private static final String TAG = "ShaudanVoice";

    private static Context appContext;
    private static MediaPlayer mediaPlayer;
    private static Vibrator vibrator;
    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final Runnable stopAction = AudioAlertPlayer::stop;

    private AudioAlertPlayer() {
    }

    /** 提前初始化中文 TTS（在服务启动时调用），避免首次提醒时初始化延迟。 */
    public static synchronized void initTts(Context context) {
        if (tts != null || ttsReady) return;
        appContext = context.getApplicationContext();
        try {
            tts = new TextToSpeech(appContext, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    int lang = tts.setLanguage(Locale.CHINA);
                    ttsReady = lang != TextToSpeech.LANG_MISSING_DATA
                            && lang != TextToSpeech.LANG_NOT_SUPPORTED;
                    Log.d(TAG, "中文TTS初始化: " + (ttsReady ? "可用" : "中文不可用"));
                } else {
                    Log.d(TAG, "中文TTS初始化失败: " + status);
                }
            });
        } catch (Exception e) {
            Log.d(TAG, "中文TTS初始化异常: " + e);
        }
    }

    public static synchronized void start(Context context, int pickup, int delivery) {
        appContext = context.getApplicationContext();
        handler.removeCallbacks(stopAction);
        playAlertSound();
        startVibration();
        handler.postDelayed(stopAction, VIBRATION_STOP_MS);
    }

    /** 顺路单：语音播报"顺路单"（附带简短小区名与高层无电梯提醒），TTS 不可用时回退到"好单"录音，震动照常。 */
    public static synchronized void startRoute(Context context, int pickup, int delivery) {
        startRoute(context, pickup, delivery, null, null, 0);
    }

    public static synchronized void startRoute(Context context, int pickup, int delivery, String deliveryAddress) {
        startRoute(context, pickup, delivery, deliveryAddress, null, 0);
    }

    public static synchronized void startRoute(Context context, int pickup, int delivery,
                                               String deliveryAddress, String preResolvedCommunity) {
        startRoute(context, pickup, delivery, deliveryAddress, preResolvedCommunity, 0);
    }

    public static synchronized void startRoute(Context context, int pickup, int delivery,
                                               String deliveryAddress, String preResolvedCommunity,
                                               int noElevatorFloor) {
        appContext = context.getApplicationContext();
        handler.removeCallbacks(stopAction);
        initTts(appContext);
        if (ttsReady && tts != null) {
            int volumePercent = appContext.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
                    .getInt(MainActivity.KEY_ALERT_VOLUME_PERCENT, MainActivity.DEFAULT_ALERT_VOLUME_PERCENT);
            Bundle params = new Bundle();
            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volumePercent / 100f);
            String community = preResolvedCommunity != null
                    ? preResolvedCommunity.trim()
                    : resolveSpokenCommunity(appContext, deliveryAddress, null);
            StringBuilder speak = new StringBuilder("顺路单");
            if (!community.isEmpty()) {
                speak.append("，").append(community);
            }
            if (noElevatorFloor > 0) {
                speak.append("，高层无电梯");
            }
            String speakText = speak.toString();
            int result = tts.speak(speakText, TextToSpeech.QUEUE_FLUSH, params, "shunlu_alert");
            Log.d(TAG, "顺路单TTS播报(" + speakText + ")结果: " + result);
        } else {
            playAlertSound();
        }
        startVibration();
        handler.postDelayed(stopAction, VIBRATION_STOP_MS);
    }

    private static final Pattern INNER_PAREN = Pattern.compile("[（(][^（）()]*[）)]");
    private static final Pattern UNCLOSED_PAREN = Pattern.compile("[（(][^（）()]*$");
    private static final Pattern MERCHANT_PAREN_SHOP = Pattern.compile(".*[（(][^）()]*店[）)].*");
    private static final Pattern MERCHANT_KEYWORDS = Pattern.compile(
            ".*(?:茶姬|奶茶|咖啡|餐厅|饭店|小吃|炸鸡|火锅|烧烤|馄饨|水饺|汤包|生煎|面馆|弄堂煲|糖炒栗子|生鲜|便利店|药店|药房|超市|旗舰店|专卖店).*");
    private static final Pattern RESIDENTIAL_HINT = Pattern.compile(
            ".*(?:小区|花园|花苑|家园|新苑|新村|公寓|大厦|广场|中心|山庄|庄园|名苑|豪庭|华庭|公馆|别墅|公园|世家|[苑园城府庭居里湾庄村宅]).*");
    private static final Pattern LEADING_FTZ = Pattern.compile("^中国\\s*(?:上海)?\\s*自由贸易试验区\\s*");
    private static final Pattern LEADING_CITY = Pattern.compile("^上海市?\\s*");
    private static final Pattern LEADING_DISTRICT = Pattern.compile(
            "^(?:浦东新?区|静安区|黄浦区|徐汇区|长宁区|普陀区|虹口区|杨浦区|闵行区|宝山区|嘉定区|金山区|松江区|青浦区|奉贤区|崇明区)\\s*");
    private static final Pattern LEADING_TOWN = Pattern.compile("^([\\u4e00-\\u9fa5]{1,4}(?:镇|街道))\\s*");
    private static final Pattern TRAILING_ROAD_NUMBER = Pattern.compile(
            "([^\\s,，、0-9期苑园区城村宅寓厦场心馆里湾府庭居庄阁轩台院]{1,4}(?:大道|公路|路|街))\\s*\\d+\\s*[弄号]");
    private static final Pattern LEADING_ROAD_PREFIX = Pattern.compile(
            "^([^\\s,，、0-9期苑园区城村宅寓厦场心馆里湾府庭居庄阁轩台院]{1,6}(?:大道|公路|路|街|巷))(?:\\s*\\d+\\s*(?:支弄|弄|号))*\\s*");
    private static final Pattern BUILDING_TAIL = Pattern.compile(
            "\\s*(?:[A-Za-z]?[0-9零一二三四五六七八九十百壹贰叁肆伍陆柒捌玖拾]+(?:\\s*-\\s*\\d+)*\\s*(?:号楼|号|栋|幢|座|单元|层|楼|室|弄|支弄|临)|(?<![A-Za-z])[A-Za-z]\\s*(?:栋|幢|座|层|楼|室|单元|块)|\\d+\\s*-\\s*\\d+).*$");
    private static final Pattern PURE_ROAD_OR_NUM = Pattern.compile(
            "^(?:[\\u4e00-\\u9fa5]{1,5}(?:区|镇|街道))?[\\u4e00-\\u9fa5]{1,7}(?:大道|公路|路|街|巷)(?:\\s*\\d+\\s*(?:支弄|弄|号|临))*$|^[0-9A-Za-z\\s-]+$");

    /**
     * 解析顺路单要语音播报的小区名：
     * 1) 优先匹配「顺路地点管理」里已登记的小区名（文字包含匹配 + 送货坐标 150 米内匹配），严格返回登记名原文；
     * 2) 若未登记过，再用通用减法剥离法去掉路号、楼号与杂字，保留简短小区名兜底。
     */
    static String resolveSpokenCommunity(Context context, String deliveryAddress,
                                         RouteMatcher.GeoPoint deliveryPoint) {
        if (context != null) {
            String marked = RouteMatcher.findCommunityPoiForSpeech(
                    PoiDb.get(context).allPois(), deliveryAddress, deliveryPoint);
            if (!marked.isEmpty()) {
                Log.d(TAG, "语音小区名命中顺路地点库: [" + deliveryAddress + "] -> [" + marked + "]");
                return marked;
            }
        }
        String fallback = extractCommunityName(deliveryAddress);
        Log.d(TAG, "语音小区名兜底提取: [" + deliveryAddress + "] -> [" + fallback + "]");
        return fallback;
    }

    /** 判断文本是否为商户店名或纯路弄门牌（不作为小区名播报）。 */
    static boolean isMerchantOrPureRoadName(String text) {
        if (text == null) return true;
        String t = text.trim();
        if (t.isEmpty()) return true;
        if (MERCHANT_PAREN_SHOP.matcher(t).matches() || MERCHANT_KEYWORDS.matcher(t).matches()) {
            return true;
        }
        String noParen = stripAllParentheticals(t);
        return PURE_ROAD_OR_NUM.matcher(noParen).matches();
    }

    static String stripAllParentheticals(String raw) {
        if (raw == null) return "";
        String s = raw;
        while (INNER_PAREN.matcher(s).find()) {
            s = INNER_PAREN.matcher(s).replaceAll(" ");
        }
        s = UNCLOSED_PAREN.matcher(s).replaceAll(" ");
        return s.replaceAll("\\s+", " ").trim();
    }

    /** 未登记地点的通用减法剥离：去掉括号、卡片杂字、省市区镇、前后路号与详细楼栋门牌。 */
    static String extractCommunityName(String address) {
        if (address == null) return "";
        String raw = address.trim();
        if (raw.isEmpty()) return "";
        String s = stripAllParentheticals(raw);
        s = OrderParser.stripCardStatusTags(s);
        s = s.replaceAll("\\*+", " ").replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return "";
        if ((MERCHANT_PAREN_SHOP.matcher(raw).matches() || MERCHANT_KEYWORDS.matcher(raw).matches())
                && !RESIDENTIAL_HINT.matcher(s).matches()) {
            return "";
        }
        s = stripLeadingRegion(s);
        Matcher trailingRoad = TRAILING_ROAD_NUMBER.matcher(s);
        if (trailingRoad.find() && trailingRoad.start() >= 2) {
            s = s.substring(0, trailingRoad.start()).trim();
        } else {
            Matcher leadingRoad = LEADING_ROAD_PREFIX.matcher(s);
            if (leadingRoad.find()) {
                String afterRoad = s.substring(leadingRoad.end()).trim();
                String strippedAfter = stripBuildingTail(afterRoad);
                if (strippedAfter.length() >= 2) {
                    s = strippedAfter;
                } else {
                    return "";
                }
            }
        }
        s = stripBuildingTail(s);
        if (s.length() < 2 || PURE_ROAD_OR_NUM.matcher(s).matches()) {
            return "";
        }
        if (s.length() > 14) {
            s = s.substring(0, 14);
        }
        return s;
    }

    private static String stripLeadingRegion(String s) {
        String out = LEADING_FTZ.matcher(s).replaceFirst("");
        out = LEADING_CITY.matcher(out).replaceFirst("");
        out = LEADING_DISTRICT.matcher(out).replaceFirst("");
        Matcher town = LEADING_TOWN.matcher(out);
        if (town.find() && out.length() - town.end() >= 2) {
            out = out.substring(town.end());
        }
        return out.trim();
    }

    private static String stripBuildingTail(String s) {
        if (s == null || s.isEmpty()) return "";
        String out = BUILDING_TAIL.matcher(s).replaceFirst("").trim();
        return out.replaceAll("^[\\s,，、·-]+|[\\s,，、·-]+$", "");
    }

    /** 高价单使用更强烈、更长的震动提醒。 */
    public static synchronized void startHighPrice(Context context, int pickup, int delivery) {
        appContext = context.getApplicationContext();
        handler.removeCallbacks(stopAction);
        playAlertSound();
        startStrongVibration();
        handler.postDelayed(stopAction, VIBRATION_STOP_MS);
    }

    public static synchronized void stop() {
        releasePlayer();
        cancelVibration();
    }

    private static void playAlertSound() {
        releasePlayer();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            AssetFileDescriptor afd = appContext.getResources().openRawResourceFd(R.raw.alert_haodan);
            mediaPlayer.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            afd.close();
            mediaPlayer.prepare();
            int volumePercent = appContext.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
                    .getInt(MainActivity.KEY_ALERT_VOLUME_PERCENT, MainActivity.DEFAULT_ALERT_VOLUME_PERCENT);
            float volume = volumePercent / 100f;
            mediaPlayer.setVolume(volume, volume);
            mediaPlayer.start();
        } catch (Exception e) {
            releasePlayer();
        }
    }

    private static void releasePlayer() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
            mediaPlayer.release();
            mediaPlayer = null;
        }
    }

    private static void startVibration() {
        cancelVibration();
        vibrator = getVibrator();
        if (vibrator == null) return;
        long[] pattern = {0, 800, 400, 800, 400};
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
    }

    private static void startStrongVibration() {
        cancelVibration();
        vibrator = getVibrator();
        if (vibrator == null) return;
        long[] pattern = {0, 1000, 300, 1000, 300, 1000, 300};
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0));
    }

    private static void cancelVibration() {
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
    }

    private static Vibrator getVibrator() {
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = (VibratorManager) appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return manager != null ? manager.getDefaultVibrator() : null;
        }
        return (Vibrator) appContext.getSystemService(Context.VIBRATOR_SERVICE);
    }
}
