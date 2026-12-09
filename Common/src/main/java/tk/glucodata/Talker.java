/*      This file is part of Juggluco, an Android app to receive and display         */
/*      glucose values from Freestyle Libre 2 and 3 sensors.                         */
/*                                                                                   */
/*      Copyright (C) 2021 Jaap Korthals Altes <jaapkorthalsaltes@gmail.com>         */
/*                                                                                   */
/*      Juggluco is free software: you can redistribute it and/or modify             */
/*      it under the terms of the GNU General Public License as published            */
/*      by the Free Software Foundation, either version 3 of the License, or         */
/*      (at your option) any later version.                                          */
/*                                                                                   */
/*      Juggluco is distributed in the hope that it will be useful, but              */
/*      WITHOUT ANY WARRANTY; without even the implied warranty of                   */
/*      MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.                         */
/*      See the GNU General Public License for more details.                         */
/*                                                                                   */
/*      You should have received a copy of the GNU General Public License            */
/*      along with Juggluco. If not, see <https://www.gnu.org/licenses/>.            */
/*                                                                                   */
/*      Sun Mar 10 11:40:55 CET 2024                                                 */


package tk.glucodata;

import static android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION;
import static android.media.AudioAttributes.USAGE_NOTIFICATION;
import static android.media.AudioAttributes.USAGE_UNKNOWN;
import static android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static tk.glucodata.Applic.DontTalk;
import static tk.glucodata.Applic.isWearable;
import static tk.glucodata.Log.doLog;
import static tk.glucodata.Natives.getInvertColors;
import static tk.glucodata.Natives.getVoicePitch;
import static tk.glucodata.Natives.getVoiceSeparation;
import static tk.glucodata.Natives.getVoiceSpeed;
import static tk.glucodata.Natives.getVoiceTalker;
import static tk.glucodata.Natives.lastglucose;
import static tk.glucodata.Natives.settouchtalk;
import static tk.glucodata.Notify.notification_audio;
import static tk.glucodata.NumberView.avoidSpinnerDropdownFocus;
import static tk.glucodata.RingTones.EnableControls;
import static tk.glucodata.settings.Settings.editoptions;
import static tk.glucodata.settings.Settings.getGenSpin;
import static tk.glucodata.settings.Settings.getProfileSpinner;
import static tk.glucodata.settings.Settings.removeContentView;
import static tk.glucodata.settings.Settings.scheduleProfiles;
import static tk.glucodata.settings.Settings.str2float;
import static tk.glucodata.util.getbutton;
import static tk.glucodata.util.getcheckbox;
import static tk.glucodata.util.getlabel;
import static tk.glucodata.util.getlocale;
import android.app.Activity;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.Set;

public class Talker {
static public final String LOG_ID="Talker";
    private TextToSpeech engine;
    volatile boolean engineReady = false;
    private android.os.PowerManager.WakeLock ttsWakeLock;

static    private float curpitch=1.0f;
static  private float curspeed=1.0f;
// volatile: written on the UI thread by applyComposeSettings()/the legacy dialog save,
// read on the BLE callback thread by selspeak(). A non-volatile long has neither atomicity
// (JLS 17.7) nor visibility, so a settings change could go unseen by the announcer until
// speechSelfCheck() next rewrote it from storage. nexttime was made volatile for the same
// reason in c6e75a691; this field was overlooked.
static private volatile long cursep=50*1000L;
static private int voicepos=-1;
static private String playstring=null;
// The chime setting for playstring: it is spoken from onInit, after the Test press has returned.
static private boolean playchime=false;
static private Spinner spinner=null;
//static final private int minandroid=24; //21
static final private int minandroid=21; //21

private static volatile boolean warnedVoiceSpeedZero=false;

/** Digits accepted in the voice-separation field, i.e. a ceiling of 9999s (2h46m39s). Public
 *  because both settings surfaces -- this class's legacy dialog and TalkerSettingsScreen --
 *  must cap identically; two literals in two files is exactly the drift that let them
 *  disagree before. The native store is 15 bits (max 32767), so every value this admits
 *  round-trips intact. */
public static final int SEPARATION_MAX_DIGITS=4;

/**
 * Reload the voice settings from the native store into the static mirrors.
 *
 * <p>Note that this doubles as the resync point for {@link SuperGattCallback#dotalk}: whenever
 * it runs, the live "speak glucose readings" switch is overwritten from storage. It is reached
 * both from {@link SuperGattCallback#initAlarmTalk} (the periodic watchdog) and, less obviously,
 * from the four public getters below — so merely rendering the TTS settings screen resyncs the
 * flag. That side effect is deliberate but easy to miss, hence the transition logging in
 * {@link SuperGattCallback#setDotalk}.
 */
static void getvalues() {
if(!DontTalk) {
    float speed=getVoiceSpeed( );
    if(speed!=0.0f) {
        warnedVoiceSpeedZero=false;
        voicepos=getVoiceTalker( );
        cursep=getVoiceSeparation( )*1000L;
        curspeed=speed;
        curpitch=getVoicePitch( );
        SuperGattCallback.setDotalk(Natives.getVoiceActive(),"getvalues/reload-from-store");
        }
    else
        reportVoiceSpeedZero();
        }
    }

/**
 * A stored voice speed of 0 makes {@link #getvalues} a silent no-op, which also means the
 * "Speak glucose" switch is never refreshed from storage — so a stale in-memory value can
 * survive indefinitely while the watchdog appears to be resyncing it every tick. That
 * indistinguishable no-op cost real time during the 2026-09-04 blackout analysis; say so once
 * (and again after any successful reload) rather than every call.
 */
private static void reportVoiceSpeedZero() {
    if(warnedVoiceSpeedZero)
        return;
    warnedVoiceSpeedZero=true;
    Log.e(LOG_ID,"getvalues: stored voice speed is 0 — voice settings, including the "
            +"'Speak glucose' switch, are NOT being reloaded from storage");
    }

static final private ArrayList<Voice> voiceChoice=new ArrayList<>();
static final private ArrayList<Runnable> voiceListeners=new ArrayList<>();

private static void notifyVoiceListeners() {
    final ArrayList<Runnable> listeners;
    synchronized(voiceListeners) {
        listeners=new ArrayList<>(voiceListeners);
        }
    if(listeners.isEmpty())
        return;
    Applic.RunOnUiThread(() -> {
        for(var listener:listeners) {
            try {
                listener.run();
                }
            catch(Throwable th) {
                Log.stack(LOG_ID,"voiceListener",th);
                }
            }
        });
    }

public static void addVoiceOptionsListener(Runnable listener) {
    if(listener==null)
        return;
    synchronized(voiceListeners) {
        if(!voiceListeners.contains(listener))
            voiceListeners.add(listener);
        }
    }

public static void removeVoiceOptionsListener(Runnable listener) {
    if(listener==null)
        return;
    synchronized(voiceListeners) {
        voiceListeners.remove(listener);
        }
    }

static String getFriendlyVoiceName(Voice voice) {
    String systemName = voice.getName();
    if (systemName.contains("-x-")) {
        String id = systemName.split("-x-")[1].split("-")[0];
        if (id.startsWith("msm")) return "Device Voice";
        switch (id) {
            case "iob": return "Voice A";
            case "iog": return "Voice B";
            case "iol": return "Voice C";
            case "iom": return "Voice D";
            case "sfg": return "Voice E";
            case "tpc": return "Voice F";
            case "tpd": return "Voice G";
            case "tpf": return "Voice H";
            default:    return "Voice (" + id.toUpperCase(java.util.Locale.ROOT) + ")";
        }
    }
    return systemName;
}

private static volatile Runnable previewDoneCallback;

public static void setPreviewDoneListener(Runnable r) {
    previewDoneCallback = r;
}

public static void previewVoice(int index) {
    if (DontTalk) return;
    var talk = SuperGattCallback.talker;
    if (talk == null || !talk.engineReady) return;
    Voice voice;
    synchronized (voiceChoice) {
        if (index < 0 || index >= voiceChoice.size()) return;
        voice = voiceChoice.get(index);
    }
    talk.setvalues();
    talk.engine.setVoice(voice);
    talk.speakPreview();
}

private void speakPreview() {
    if (DontTalk) return;
    final String wordsId="voice_preview#"+utteranceSeq.incrementAndGet();
    boolean queued=false;
    try {
      synchronized (queueLock) {
        synchronized (focus) {
            lastWordsId=wordsId;
            focus.claim(wordsId,!notifyfocus);
        }
        if (android.os.Build.VERSION.SDK_INT >= minandroid) {
            engine.setAudioAttributes(mediaAudio);
            try {
                queued=engine.speak("This is a voice preview.", TextToSpeech.QUEUE_FLUSH, null, wordsId)==TextToSpeech.SUCCESS;
            } finally {
                engine.setAudioAttributes(notification_audio);
            }
        } else {
            queued=engine.speak("This is a voice preview.", TextToSpeech.QUEUE_FLUSH, null, wordsId)==TextToSpeech.SUCCESS;
        }
      }
    } catch (Throwable th) {
        Log.stack(LOG_ID, "speakPreview failed", th);
    } finally {
        if (!queued) focus.release(wordsId);
    }
}

public static void stopPreview() {
    var talk = SuperGattCallback.talker;
    if (talk != null && talk.engine != null) {
        synchronized (talk.queueLock) {
            talk.engine.stop();
            }
        talk.setvoice();
    }
    var cb = previewDoneCallback;
    if (cb != null) Applic.RunOnUiThread(cb);
}

public static ArrayList<String> getVoiceNames() {
    ArrayList<String> names=new ArrayList<>();
    synchronized(voiceChoice) {
        for(var voice:voiceChoice) {
            names.add(getFriendlyVoiceName(voice));
            }
        }
    return names;
    }

public static int getSelectedVoiceIndex() {
    getvalues();
    return voicepos;
    }

public static int getSeparationSeconds() {
    getvalues();
    return (int)(cursep/1000L);
    }

public static float getSelectedSpeed() {
    getvalues();
    return curspeed;
    }

public static float getSelectedPitch() {
    getvalues();
    return curpitch;
    }

public static void ensureComposeTalker(Context context) {
    if(!DontTalk&&SuperGattCallback.talker==null)
        SuperGattCallback.newtalker(context);
    }

public static void applyComposeSettings(Context context, boolean speakGlucose, boolean touchTalk, boolean speakMessages, boolean speakAlarms, boolean mediaSound, boolean overrideSilent, float speed, float pitch, int separationSeconds, int selectedVoice) {
    if(DontTalk)
        return;
    // Log the whole write before applying it. This is the only path by which the Compose
    // settings screen persists voice settings, and it is where the 2026-09-04 blackout
    // started: a single tap wrote speakGlucose=false and nothing recorded that it had
    // happened. Log.e so it survives doLog=false; these writes are user-initiated and rare.
    Log.e(LOG_ID,"applyComposeSettings: speakGlucose="+speakGlucose
            +" touchTalk="+touchTalk+" speakMessages="+speakMessages
            +" speakAlarms="+speakAlarms+" mediaSound="+mediaSound
            +" overrideSilent="+overrideSilent+" speed="+speed+" pitch="+pitch
            +" separationSeconds="+separationSeconds+" selectedVoice="+selectedVoice);
    curspeed=speed;
    curpitch=pitch;
    setSeparationMs(Math.max(1,separationSeconds)*1000L);
    if(selectedVoice>=0)
        voicepos=selectedVoice;

    if(overrideSilent) {
        Natives.setSoundType(AudioAttributes.USAGE_ALARM);
        }
    else if(mediaSound) {
        Natives.setSoundType(AudioAttributes.USAGE_MEDIA);
        }
    else {
        Natives.setSoundType(isWearable ? USAGE_ASSISTANCE_SONIFICATION : AudioAttributes.USAGE_NOTIFICATION);
        }
    Notify.makenotification_audio();

    SuperGattCallback.setDotalk(speakGlucose,"compose-settings-save");
    settouchtalk(touchTalk);
    Natives.setspeakmessages(speakMessages);
    Natives.setspeakalarms(speakAlarms);
    Natives.saveVoice(curspeed,curpitch,(int)(cursep/1000L),voicepos,SuperGattCallback.dotalk);

    final boolean hasAny=speakGlucose||touchTalk||speakMessages||speakAlarms;
    if(hasAny&&SuperGattCallback.talker==null)
        SuperGattCallback.newtalker(context);
    var talk=SuperGattCallback.talker;
    if(talk!=null) {
        talk.setvalues();
        talk.setvoice();
        }
    if(speakGlucose)
        VoiceReadings.markUsed(context);
    VoiceReadings.changed();
    }

/**
 * Flips only "Speak glucose", keeping the voice, interval and every other speech option
 * (alarm speech in particular) as they are. Quick controls (dashboard, notification) use this.
 */
public static void setSpeakGlucose(Context context,boolean on) {
    if(DontTalk)
        return;
    getvalues();
    SuperGattCallback.setDotalk(on,"quick-toggle");
    Natives.saveVoice(curspeed,curpitch,(int)(cursep/1000L),voicepos,on);
    if(on) {
        // Speak on the next reading rather than a full interval after the tap.
        nexttime=0L;
        if(SuperGattCallback.talker==null)
            SuperGattCallback.newtalker(context);
        }
    else if(!shouldtalk()) {
        SuperGattCallback.endtalk();
        }
    }

public static void finishComposeSession() {
    if(!DontTalk&&!shouldtalk())
        SuperGattCallback.endtalk();
    }

public static void selectProfile(Context context,int profile) {
    if(DontTalk)
        return;
    if(profile==Natives.getProfile())
        return;
    Natives.setProfile(profile);
    SuperGattCallback.initAlarmTalk();
    VoiceReadings.changed();
    ensureComposeTalker(context);
    notifyVoiceListeners();
    }

static final AudioAttributes mediaAudio = new AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build();

public static void testCurrentValue(Context context) {
    if(DontTalk)
        return;
    var current = CurrentDisplaySource.resolveCurrent(Notify.glucosetimeout);
    var say=current!=null?GlucoseSpeech.format(context,current):context.getString(R.string.tts_missed_readings);
    var talk=SuperGattCallback.talker;
    if(talk!=null && talk.engineReady) {
        talk.setvalues();
        talk.setvoice();
        // Use media stream so test is audible regardless of notification mute
        final boolean chime=getChimeBeforeGlucose(context);
        if(android.os.Build.VERSION.SDK_INT >= minandroid)
            talk.speak(say, mediaAudio, chime);
        else
            talk.speak(say, chime);
        return;
        }
    // Engine not ready yet — queue for after init
    playchime=getChimeBeforeGlucose(context);
    playstring=say;
    if(talk==null)
        SuperGattCallback.newtalker(context);
    }

void setvalues() {
if(!DontTalk) {
   var gine=engine;
    if(gine!=null) {
        var loc=getlocale();
        gine.setLanguage(loc);
        gine.setPitch( curpitch);
        gine.setSpeechRate( curspeed);
        }
       }
    }
void setvoice() {
if(!DontTalk) {
    if(engine==null)
        return;
    if(voicepos>=0&& voicepos<voiceChoice.size()) {
        var vo= voiceChoice.get(voicepos);
        engine.setVoice(voiceChoice.get(voicepos));
        {if(doLog) {Log.i(LOG_ID,"after setVoice "+vo.getName());};};
        }
    else {
        {if(doLog) {Log.i(LOG_ID,"setVoice out of range");};};
        voicepos=0;
        }
      }
    }
void destruct() {
if(!DontTalk) {
    engineReady = false;
    if (ttsWakeLock != null && ttsWakeLock.isHeld()) ttsWakeLock.release();
    if(engine!=null) {
        // No progress callback follows shutdown(), so words still holding focus would keep it.
        focus.release(lastWordsId);
        engine.shutdown();
        engine=null;
        }
    synchronized(voiceChoice) {
        voiceChoice.clear();
        }
    }
    }

 Talker(Context cont) {
if(!DontTalk) {

//    var context=cont==null?Applic.getContext():cont;
    var context=Applic.app;
     engine=new TextToSpeech(context, new TextToSpeech.OnInitListener() {
       @Override
      public void onInit(int status) {
        
       try {
         var gine=engine;
         if(gine==null) {
            Log.e(LOG_ID,"engine==null");
            return;
            }
         if(status ==TextToSpeech.SUCCESS) {
            engineReady = true;
            gine.addEarcon(LeadIn.SILENCE_EARCON,context.getPackageName(),R.raw.voice_lead_in);
            gine.addEarcon(LeadIn.CHIME_EARCON,context.getPackageName(),R.raw.voice_chime);
            setvalues();
            if (android.os.Build.VERSION.SDK_INT >= minandroid) {
                Set<Voice> voices=gine.getVoices();
                if(voices==null) {
                    {if(doLog) {Log.i(LOG_ID,"voices==null");};};
                    }
                else {
                    var loc=getlocale();
                    var lang=loc.getLanguage();
                    {if(doLog) {Log.i(LOG_ID,"lang="+lang);};};

                    var filtered=new ArrayList<Voice>();
                    for(var voice:voices) {
                        if(!lang.equals(voice.getLocale().getLanguage())) continue;
                        // Skip network-only voices — not reliably available offline
                        if(voice.isNetworkConnectionRequired()) continue;
                        // Skip voices that are listed but not actually installed
                        if(voice.getFeatures().contains(android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                        // Skip base locale placeholder — not a selectable voice
                        if(voice.getName().endsWith("-language")) continue;
                        filtered.add(voice);
                        }
                    filtered.sort(Comparator.comparing(Voice::getName));
                    synchronized(voiceChoice) {
                        voiceChoice.clear();
                        voiceChoice.addAll(filtered);
                        }
                    var spin=spinner;
                    if(spin!=null) {
                        {if(doLog) {Log.i(LOG_ID,"Talker spinner!=null");};};
                          Applic.RunOnUiThread(() -> {
                            spin.setAdapter(new RangeAdapter<Voice>(voiceChoice, Applic.app, voice -> {
                                    return getFriendlyVoiceName(voice);
                                    }));
                            if(voicepos>=0&&voicepos<voiceChoice.size())
                                spin.setSelection(voicepos);
                            });
                        }
                    }
                setvoice();
                notifyVoiceListeners();
            }
             if(playstring!=null) {
                 speak(playstring,playchime);
                 playstring=null;
                 }
           }
         else {
             // A failed init is a dead engine that we already know about, so arm
             // needsReinit() now instead of waiting for speak() to discover it.
             // speak() does not check engineReady — it calls engine.speak() anyway,
             // which returns ERROR — so the watchdog would eventually recreate this
             // talker, but only after REINIT_FAILURE_THRESHOLD announcement cycles.
             // selspeak() advances nexttime before calling speak(), so each of those
             // wasted attempts costs a whole voice-separation interval: at the 999s
             // separation seen in the 09-02..09-08 traces that is 33 minutes of
             // avoidable silence after every failed init.
             health.markDead();
             Log.e(LOG_ID,"status = TextToSpeech.ERROR — marking talker for recreate");
             }
         {if(doLog) {Log.i(LOG_ID,"after onInit");};};
          }
       catch(Throwable th) {
         Log.stack(LOG_ID,"Talker.onInit",th);
         }
            }
          });
    android.os.PowerManager pm = (android.os.PowerManager) Applic.app.getSystemService(android.content.Context.POWER_SERVICE);
    if (pm != null) {
        ttsWakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "glucodroid:tts");
        ttsWakeLock.setReferenceCounted(false);
    }

    engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {

        @Override
        public void onDone(String utteranceId) {
            if(doLog) {Log.i(LOG_ID,"onDone "+utteranceId);};
            // The words that follow the lead-in still need the focus speak() took for them.
            if(LeadIn.isLeadIn(utteranceId))
                return;
            // Speech owns a separate request, so ending it cannot release an active alarm.
            focus.release(utteranceId);
            if (ttsWakeLock != null && ttsWakeLock.isHeld()) ttsWakeLock.release();
            if (utteranceId != null && utteranceId.startsWith("voice_preview#")) {
                var cb = previewDoneCallback;
                if (cb != null) Applic.RunOnUiThread(cb);
            }
        }

        // stop(), or a later QUEUE_FLUSH, ends an utterance with this instead of onDone/onError -
        // also when it is flushed while its lead-in plays, before its words ever start.
        @Override
        public void onStop(String utteranceId,boolean interrupted) {
            if(doLog) {Log.i(LOG_ID,"onStop "+utteranceId+" interrupted="+interrupted);};
            if(LeadIn.isLeadIn(utteranceId))
                return;
            focus.release(utteranceId);
            // GlucoDroid: only release the wake lock when the utterance was queued but never
            // started (interrupted=false). When interrupted=true a newer utterance from
            // QUEUE_FLUSH is already in flight; the lock acquired for it must not be dropped
            // here - its own onDone/onError releases it.
            if (!interrupted && ttsWakeLock != null && ttsWakeLock.isHeld()) ttsWakeLock.release();
            if (utteranceId != null && utteranceId.startsWith("voice_preview#")) {
                var cb = previewDoneCallback;
                if (cb != null) Applic.RunOnUiThread(cb);
            }
            }

        @Override
        public void onError(String utteranceId) {
            if(doLog) {Log.i(LOG_ID,"onError "+utteranceId);};
            // A lead-in that failed to play is skipped; the words queued after it still play.
            if(LeadIn.isLeadIn(utteranceId))
                return;
            focus.release(utteranceId);
            if (ttsWakeLock != null && ttsWakeLock.isHeld()) ttsWakeLock.release();
            if (utteranceId != null && utteranceId.startsWith("voice_preview#")) {
                var cb = previewDoneCallback;
                if (cb != null) Applic.RunOnUiThread(cb);
            }
            }
        @Override
        public void onStart(String utteranceId) {
            if(doLog) {Log.i(LOG_ID,"onStart "+utteranceId);};
            // Every queue path, including preview, claims its unique owner before playback.
            // A delayed start must never move ownership back to a flushed utterance.
            }

    });
    if(doLog) {Log.i(LOG_ID,"after new TextToSpeech");};
    if(android.os.Build.VERSION.SDK_INT >= minandroid)
        engine.setAudioAttributes(notification_audio);
        }
   }

/**
 * Hand an utterance to the engine.
 *
 * @return true only when the engine accepted it, i.e. when an
 *         {@link UtteranceProgressListener} callback is guaranteed to follow. Callers that
 *         ration announcements must not charge the separation interval for an utterance that
 *         never reached the engine (see {@link #selspeak}), and callers holding transient audio
 *         focus must release it themselves on false.
 */
public boolean speak(String message) {
    return speak(message,false);
    }

/**
 * As {@link #speak(String)}, optionally sounding the glucose chime first.
 *
 * <p>Audio focus is taken before anything is queued. It used to be requested from onStart, once
 * the first word was already playing, so music or navigation was still at full level over it.
 * The words then follow a short lead-in, see {@link LeadIn}.
 */
boolean speak(String message,boolean chime) {
    return speak(message,notification_audio,chime);
    }

// Fraction of the stream's max volume that is the minimum allowed for TTS output.
// Prevents silence when the user (or system) drives the stream to zero.
private static final float MIN_TTS_VOLUME_FRACTION = 0.25f;

private static int usageToStreamType(int usage) {
    switch (usage) {
        case AudioAttributes.USAGE_ALARM: return AudioManager.STREAM_ALARM;
        case AudioAttributes.USAGE_MEDIA: return AudioManager.STREAM_MUSIC;
        // Wear speech is spoken with USAGE_ASSISTANCE_SONIFICATION (see the isWearable
        // branch below setting Natives.setSoundType()). Android's own AudioAttributes ->
        // legacy-stream mapping routes that usage to STREAM_SYSTEM, not STREAM_NOTIFICATION
        // - falling through to the notification case guarded/logged the wrong stream on
        // Wear (greptile #79 review).
        case USAGE_ASSISTANCE_SONIFICATION: return AudioManager.STREAM_SYSTEM;
        default:                            return AudioManager.STREAM_NOTIFICATION;
    }
}

private static String streamName(int stream) {
    switch (stream) {
        case AudioManager.STREAM_ALARM:        return "ALARM";
        case AudioManager.STREAM_MUSIC:        return "MUSIC";
        case AudioManager.STREAM_NOTIFICATION: return "NOTIFICATION";
        case AudioManager.STREAM_SYSTEM:       return "SYSTEM";
        default:                               return "stream" + stream;
    }
}

/**
 * Logs everything downstream of the TTS engine that can make an accepted, completed
 * utterance inaudible without the engine ever reporting a failure: the target stream's
 * current/max volume, whether that stream is muted by policy (which {@link
 * AudioManager#getStreamVolume} does not reflect - a stream muted by ringer mode or DND can
 * still read a normal volume index), the device ringer mode and notification interruption
 * filter (DND), and whether {@link #ensureMinStreamVolume} judged a bump necessary.
 *
 * <p>Filed as https://github.com/GlucoDroid/app/issues/78: two capture windows showed a
 * perfect success/onStart/onDone record from the engine while Rob heard nothing, and none of
 * this state was ever logged to tell the two situations apart.
 */
private static void logAudioState(String callSite, int stream, AudioManager am, boolean bumped) {
    try {
        final int vol = am.getStreamVolume(stream);
        final int max = am.getStreamMaxVolume(stream);
        final boolean muted = android.os.Build.VERSION.SDK_INT >= 23 && am.isStreamMute(stream);
        final int ringerMode = am.getRingerMode();
        // Fetch our own handle rather than Notify.notificationManager - that field is
        // per-instance (set up alongside a specific notification, not a singleton), so it
        // is not reliably populated at arbitrary announcement time.
        final var nm = (android.app.NotificationManager) Applic.app.getSystemService(Context.NOTIFICATION_SERVICE);
        final int filter = (nm != null && android.os.Build.VERSION.SDK_INT >= 23)
                ? nm.getCurrentInterruptionFilter() : -1;
        Log.i(LOG_ID, "audioState[" + callSite + "] stream=" + streamName(stream)
                + " volume=" + vol + "/" + max
                + " muted=" + muted
                + " ringerMode=" + ringerMode
                + " interruptionFilter=" + filter
                + " bumpedToMin=" + bumped);
    } catch (Throwable th) {
        Log.stack(LOG_ID, "logAudioState", th);
    }
}

/**
 * @param usage the {@code AudioAttributes.USAGE_*} the utterance is actually being spoken
 *              with. Must NOT be assumed to be {@link Natives#getSoundType()}: {@link
 *              #speak(String, AudioAttributes)} speaks with a one-shot override (e.g. the
 *              Test button's {@link #mediaAudio}), and checking the persisted type there
 *              would guard the wrong stream — bumping the alarm stream's volume while
 *              silently playing on the music stream, or vice versa.
 */
private static void ensureMinStreamVolume(int usage) {
    try {
        AudioManager am = (AudioManager) Applic.app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        final int stream = usageToStreamType(usage);
        final int maxVol = am.getStreamMaxVolume(stream);
        final int minVol = Math.max(1, Math.round(maxVol * MIN_TTS_VOLUME_FRACTION));
        final boolean bump = am.getStreamVolume(stream) < minVol;
        // Log before the bump: the whole point is to see the volume as it actually was
        // going into this announcement, not the value we just forced it to.
        logAudioState("speak", stream, am, bump);
        if (bump) {
            am.setStreamVolume(stream, minVol, 0);
        }
    } catch (Throwable th) {
        Log.stack(LOG_ID, "ensureMinStreamVolume", th);
    }
}

private boolean queueSpeech(String message,boolean chime) {
    if(!DontTalk) {
        // Unique, so a callback for an earlier utterance of the same value cannot release this
        // one's focus.
        final String wordsId=message+"#"+utteranceSeq.incrementAndGet();
        boolean queued=false;
        try {
            // One read: destruct() nulls the field from another thread, and this makes three calls.
            final TextToSpeech gine=engine;
            final int speakResult;
            // An utterance is now several queue calls. Unlocked, a second speak() could flush
            // between this one's lead-in and its words, and these older words would then be
            // appended after the newer ones instead of being replaced by them. Claiming inside
            // the lock keeps the focus owner the utterance that was queued last.
            // Held until onDone/onError (15s ceiling): without it the CPU may doze between the
            // engine accepting the utterance and it actually playing.
            if (ttsWakeLock != null && !ttsWakeLock.isHeld()) ttsWakeLock.acquire(15_000L);
            synchronized(queueLock) {
            synchronized(focus) {
                lastWordsId=wordsId;
                focus.claim(wordsId,!notifyfocus);
                }
            speakResult=LeadIn.queue(new LeadIn.Engine() {
                @Override
                public int playEarcon(String earcon,int queueMode,String utteranceId) {
                    return gine.playEarcon(earcon,queueMode,null,utteranceId);
                    }
                @Override
                public int speak(String text,int queueMode,String utteranceId) {
                    return gine.speak(text,queueMode,null,utteranceId);
                    }
                },message,wordsId,chime);
                }
            if(speakResult==TextToSpeech.SUCCESS) {
                queued=true;
                health.record(true,engineReady);
                if(doLog) {Log.i(LOG_ID,"success speak "+message);}
                return true;
                }
             else {
                health.record(false,engineReady);
                Log.e(LOG_ID,"failed speak "+message+" consecutiveFailures="+health.consecutiveFailures());
                }
            }
        catch(Throwable th) {
            // A dead/unbound TTS engine can fail by throwing (e.g. a dead Binder) rather than
            // returning a non-SUCCESS result - count it the same way, or needsReinit() never
            // trips for that failure mode.
            health.record(false,engineReady);
            Log.stack(LOG_ID,"speak failed",th);
            }
        finally {
            // Nothing will call onDone for words that were never queued, and the listener
            // ignores the lead-in, so the focus taken above is ours to give back - and so is
            // the wake lock.
            if(!queued) {
                focus.release(wordsId);
                if (ttsWakeLock != null && ttsWakeLock.isHeld()) ttsWakeLock.release();
                }
            }
        }
    return false;
    }

/** Held across every write to the engine's queue, so one utterance's items stay together. */
private final Object queueLock=new Object();

/** Static, as the focus it tracks is: a replaced Talker's late callbacks must not release it. */
private static final SpeechFocus focus=new SpeechFocus(new SpeechAudioFocus());
private static final java.util.concurrent.atomic.AtomicLong utteranceSeq=new java.util.concurrent.atomic.AtomicLong();
/** The words this Talker last claimed focus for, released by destruct(). */
private volatile String lastWordsId;

/** Transfer outstanding speech and the closing delay before dropping alarm focus. */
static SpeechFocus.Hold finishAlarmFocus(boolean closingAnnouncement) {
    synchronized(focus) {
        notifyfocus=false;
        return focus.handoff(closingAnnouncement,Notify::doTurnFocusoff);
    }
}

private static final String PREFS="tk.glucodata_preferences";
private static final String KEY_CHIME="voice_chime_before_glucose";

/** Whether glucose announcements start with a short chime. Off unless the user turns it on. */
public static boolean getChimeBeforeGlucose(Context context) {
    return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean(KEY_CHIME,false);
    }

public static void setChimeBeforeGlucose(Context context,boolean chime) {
    context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putBoolean(KEY_CHIME,chime).apply();
    }

// Tracks real engine health, as opposed to istalking() which only checks that
// SuperGattCallback.talker is non-null. A talker object surviving a TTS-service disconnect
// (e.g. com.google.android.tts auto-updating overnight, which unbinds the TextToSpeech
// connection permanently until reconstructed) still passes istalking(), so nothing ever healed
// it. Observed in the field: "TextToSpeech: Disconnected from TTS engine" once after a
// com.google.android.tts package REPLACE, then 172 consecutive "failed speak"/"not bound to TTS
// engine" results with zero recovery over 4+ days. Refusals before onInit are not counted -
// see SpeakHealth.record().
private final SpeakHealth health=new SpeakHealth();

/** True once repeated real speak failures show the engine is dead and must be reconstructed. */
public boolean needsReinit() {
    return health.needsReinit();
    }
static volatile boolean notifyfocus=false;
//private static final AudioAttributes notification_audio = (new AudioAttributes.Builder()) .setLegacyStreamType(TextToSpeech.Engine.DEFAULT_STREAM) .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH) .build(); 
//private static final AudioAttributes notification_audio =(android.os.Build.VERSION.SDK_INT >= 21)?new AudioAttributes.Builder().setUsage(isWearable? USAGE_ASSISTANCE_SONIFICATION:USAGE_NOTIFICATION ) .build():null;
//private static final AudioAttributes notification_audio = notification_audio;
/**
 * Speak with a one-shot audio-attribute override, restoring {@link Notify#notification_audio}
 * afterwards. This is the overload the alarm path uses.
 *
 * <p>Reads {@code engine} into a local: {@link #destruct} nulls it from another thread, so the
 * two setAudioAttributes() calls bracketing the utterance could each dereference null while an
 * alarm was being announced. The single-argument {@link #speak(String)} swallows that in its own
 * try/catch; this overload did not, so the throw escaped onto the caller's thread - for
 * {@link Notify} that is a scheduler thread mid-alarm.
 *
 * @return true only when the engine accepted the utterance. See {@link #speak(String)}.
 */
public boolean speak(String message, AudioAttributes attr) {
    return speak(message,attr,false);
    }

boolean speak(String message, AudioAttributes attr, boolean chime) {
    if(DontTalk)
        return false;
    final TextToSpeech gine=engine;
    if(gine==null) {
        Log.e(LOG_ID,"speak(message,attr): engine already shut down, dropping \""+message+"\"");
        return false;
        }
    final boolean override=android.os.Build.VERSION.SDK_INT >= minandroid && attr!=notification_audio;
    boolean spoken=false;
    // Locked so another speak() cannot queue under these attributes, or restore them, between
    // the override and this utterance. queueSpeech() takes the same lock again.
    synchronized(queueLock) {
    try {
        // Refresh even the default attributes: the Media setting can change while this
        // engine stays alive. Otherwise it keeps speaking on its old stream until restart.
        gine.setAudioAttributes(attr);
        // Guard the stream this call is actually about to use, not the persisted
        // Natives.getSoundType() - see ensureMinStreamVolume(int)'s javadoc.
        ensureMinStreamVolume(attr!=null ? attr.getUsage() : Natives.getSoundType());
        spoken=queueSpeech(message,chime);
        }
    catch(Throwable th) {
        Log.stack(LOG_ID,"speak(message,attr)",th);
        }
    finally {
        // Restore in a finally: leaving the override in place would apply the alarm's
        // attributes to every subsequent routine announcement.
        if(override) {
            try {
                gine.setAudioAttributes(notification_audio);
                }
            catch(Throwable th) {
                Log.stack(LOG_ID,"speak(message,attr) restore",th);
                }
            }
         }
        }
    return spoken;
    }
// volatile: written and read from the announce path and the settings/UI thread alike.
volatile static long nexttime=0L;

/** Guards the announcement slot: nexttime, lastClaimAt and the cursep a claim is computed from
 *  move together. selspeak() runs on the BLE callback thread and setSeparationMs() on the UI
 *  thread; unsynchronized, a lowered separation could either be computed from a stale claim (one
 *  early repeat) or be overwritten by a claim still using the old separation (the full old wait). */
private static final Object slotLock=new Object();
/** Wall-clock ms of the last slot selspeak() claimed, 0 before the first. Set atomically with
 *  nexttime, which the time an utterance was accepted cannot be. */
private static long lastClaimAt=0L;

/**
 * Apply a user-chosen separation. The slot selspeak() already claimed was computed from the old
 * value, so without this a lowered separation only took effect after one more full old interval:
 * dropping 9999s to 60s meant up to 2h46m of silence before the new setting was observable.
 */
static void setSeparationMs(long separationMs) {
    final long previous;
    final long next;
    synchronized(slotLock) {
        previous=cursep;
        cursep=separationMs;
        if(separationMs<previous)
            nexttime=AnnounceSlot.nextSlotAfterSeparationChange(nexttime,lastClaimAt,separationMs);
        next=nexttime;
        }
    if(doLog&&separationMs!=previous) {Log.i(LOG_ID,"separation "+previous+" -> "+separationMs+"ms, nexttime="+next);}
    }

void selspeak(String message) {
    if(!DontTalk) {
        var now=System.currentTimeMillis();
        final boolean intervalElapsed = now>nexttime;
        final boolean withinSchedule = SpeakSchedule.INSTANCE.isWithinSchedule(Applic.app);
        if(doLog) {
            Log.i(LOG_ID, "selspeak intervalElapsed=" + intervalElapsed
                    + " (now=" + now + " nexttime=" + nexttime + " cursep=" + cursep + ")"
                    + " withinSchedule=" + withinSchedule);
            }
        if(intervalElapsed && withinSchedule) {
            // Claim the slot before speaking, so two readings arriving back to back cannot
            // both announce — then hand nearly all of it back if the engine refused the
            // utterance. Charging a failed attempt the full separation interval made the
            // engine-health watchdog's detection latency scale with a user setting, which
            // is backwards: consecutiveSpeakFailures counts announcement *attempts*, and
            // attempts only happen once per cursep, so REINIT_FAILURE_THRESHOLD=2 meant a
            // dead engine went unnoticed for 2 x cursep. At the 300s separation this app
            // was usually run with that is 10 minutes; at the 999s in the 09-02..09-08
            // traces it is 33 minutes, and every further failure cost another 16m39s of
            // silence. Retrying on the next reading instead makes detection ~2 minutes
            // regardless of how the user has set the interval.
            //
            // The claim re-checks the gate under slotLock (see there); speak() itself runs
            // outside it, since a TTS binder call must not stall a settings save.
            final long sep;
            synchronized(slotLock) {
                if(now<=nexttime)
                    return; // a concurrent reading claimed this slot first
                sep=cursep;
                nexttime=AnnounceSlot.nextSlotAfterAttempt(now,sep,true);
                lastClaimAt=now;
                }
            if(!speak(message,getChimeBeforeGlucose(Applic.app))) {
                final long retry=AnnounceSlot.nextSlotAfterAttempt(now,sep,false);
                synchronized(slotLock) {
                    nexttime=AnnounceSlot.slotAfterRefusal(nexttime,lastClaimAt,now,retry);
                    }
                }
            }
        else if(doLog) {
            Log.i(LOG_ID, "selspeak SKIPPED message=\"" + message + "\"");
            }
          }
    }
static final private double base2=Math.log(2);
static final private double multiplyer=10000.0/base2;
private static int ratio2progress(float ratio) {
    if(DontTalk)
        return 0;
     else {
        if(ratio<0.18)
            return 0;
        return (int)Math.round(Math.log(ratio)*multiplyer)+25000;
          }
    }
private static float progress2ratio(int progress) {
    if(DontTalk)
        return 0;
     else {
        return (float)Math.exp((double)(progress-25000)/multiplyer);
        }
    }

private static View[] slider(MainActivity context,float init) {
    if(!DontTalk) {
        var speed=new SeekBar(context);
    //    speed.setMin(-25000);
        speed.setMax(50000);
        speed.setProgress(ratio2progress(init));
        var displayspeed=new EditText(context);
    //    displayspeed.setPadding(0,0,0,0);
            displayspeed.setImeOptions(editoptions);
        displayspeed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        displayspeed.setMinEms(2);
        String formstr=String.format(Locale.US, "%.2f",init);
        speed.setLayoutParams(new ViewGroup.LayoutParams(  MATCH_PARENT, WRAP_CONTENT));
        displayspeed.setText( formstr);

            
        speed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public  void onProgressChanged (SeekBar seekBar, int progress, boolean fromUser) {
                float num=progress2ratio(progress);
                String form=String.format(Locale.US, "%.2f",num);
                displayspeed.setText( form);
                {if(doLog) {Log.i(LOG_ID,"onProgressChanged "+form);};};
                }
            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                {if(doLog) {Log.i(LOG_ID,"onStartTrackingTouch");};};
                }
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                {if(doLog) {Log.i(LOG_ID,"onStopTrackingTouch");};};
                }
            });

            displayspeed.setOnEditorActionListener( new TextView.OnEditorActionListener() {
                @Override
                public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER || actionId == EditorInfo.IME_ACTION_DONE) {
                     {if(doLog) {Log.i(LOG_ID,"onEditorAction");};};
                    var speedstr=v.getText().toString();
                    if(speedstr != null) {
                        float    curspeed = str2float(speedstr);
                        speed.setProgress(ratio2progress(curspeed));
                        {if(doLog) {Log.i(LOG_ID,"onEditorAction: "+speedstr+" "+curspeed);};};
                         tk.glucodata.help.hidekeyboard(context);
                        }
                    return true;
                   }
                return false;
                }});
                /*
            displayspeed.addTextChangedListener( new TextWatcher() {
                       public void afterTextChanged(Editable ed) {
                var speedstr=ed.toString();
                if(speedstr != null) {
                    float    curspeed = str2float(speedstr);
                    speed.setProgress(ratio2progress(curspeed));
                    {if(doLog) {Log.i(LOG_ID,"afterTextChanged: "+speedstr+" "+curspeed);};};
                    }

                           }
                       public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                       public void onTextChanged(CharSequence s, int start, int before, int count) { }
                      });*/

        return new View[] {speed,displayspeed};
        }
    else return null;
    }
public static boolean shouldtalk() {
    if(!DontTalk) {
        return  SuperGattCallback.dotalk||Natives.gettouchtalk()||Natives.speakmessages()||Natives.speakalarms();
        }
    else
        return false;
    }
public  static boolean istalking() {
    if(DontTalk)
        return false;
    else
        return SuperGattCallback.talker!=null;
    }
private static void cleanupConfigOverlay(MainActivity context, View layout) {
    tk.glucodata.help.hidekeyboard(context);
    removeContentView(layout);
    spinner=null;
    if(LegacyScreensAccess.getMenusOn())
        LegacyScreensAccess.get().openMenus(context);
    context.lightBars(!getInvertColors( ));
    }

public static View createConfigView(MainActivity context, Runnable onClose) {
    return createConfigView(context, onClose, null);
    }

public static View createConfigView(MainActivity context, Runnable onClose, Runnable onProfileChange) {
    return makeConfigView(context,false,onClose,onProfileChange);
    }

private static View makeConfigView(MainActivity context, boolean overlayMode, Runnable onClose, Runnable onProfileChange) {
    if(DontTalk) {
        return new View(context);
        }
    if(!istalking()) {
        SuperGattCallback.newtalker(context);
        }

    var separation=new EditText(context);

    separation.setImeOptions(editoptions);
    separation.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    separation.setMinEms(2);
    int sep=(int)(cursep/1000L);
    separation.setText(sep+"");
    // Match the Compose settings screen, which caps typed input at the same 4 digits
    // (TalkerSettingsScreen.kt: input.filter { it.isDigit() }.take(4)). 9999s is 2h46m39s,
    // comfortably inside the native store's 15-bit field (settings.hpp: uint16_t voicesep :
    // 15, max 32767), so no entry this field accepts can silently truncate on the way down.
    //
    // Attached AFTER setText on purpose: InputFilters run on setText too, so installing this
    // first would display a pre-existing longer value as its first four digits — 40000 shown
    // as "4000", then saved as 4000 on the next save. Filtering only subsequent edits shows
    // the stored value honestly, exactly as the Compose screen does.
    separation.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(SEPARATION_MAX_DIGITS)});
    var seplabel=getlabel(context,context.getString(R.string.secondsbetween));
    float density=GlucoseCurve.metrics.density;
    int pad=(int)(density*3);
    seplabel.setPadding(pad*3,0,0,0);
    var speeds=slider(context,curspeed);

    var pitchs=slider(context,curpitch);
    var cancel=getbutton(context,R.string.cancel);

    var save=getbutton(context,R.string.save);
    var width= GlucoseCurve.getwidth();
    var speedlabel=getlabel(context,context.getString(R.string.speed));
    speedlabel.setPadding(pad,0,pad*2,0);
    var pitchlabel=getlabel(context,context.getString(R.string.pitch));
    pitchlabel.setPadding(pad,0,pad*2,0);
    var voicelabel=getlabel(context,context.getString(R.string.talker));
    var active=getcheckbox(context,R.string.speakglucose, SuperGattCallback.dotalk);
    active.setPadding(0,0,pad*3,0);

    var mediasound=getcheckbox(context,"MEDIA", Natives.getSoundType( )==AudioAttributes.USAGE_MEDIA);
    mediasound.setOnCheckedChangeListener(
             (buttonView,  isChecked) -> {
                 if (isChecked) {
                     Natives.setSoundType(AudioAttributes.USAGE_MEDIA);
                 } else {
                     Natives.setSoundType(isWearable ? USAGE_ASSISTANCE_SONIFICATION : AudioAttributes.USAGE_NOTIFICATION);
                 }
                 Notify.makenotification_audio();
                    }
                    );


    var test=getbutton(context,context.getString(R.string.test));
    if(spinner!=null) {
            {if(doLog) {Log.i(LOG_ID, "Talker.config spinner=!null");};};
            try {
            ViewGroup par = (ViewGroup) spinner.getParent();
            if (par != null)
                par.removeView(spinner);
            }
        catch (Throwable th) {
            Log.stack(LOG_ID,"spinner",th);
            }
        }
    else
            Log.i(LOG_ID,"Talker.config spinner==null");
    var spin= spinner!=null?spinner:((android.os.Build.VERSION.SDK_INT >= minandroid)? (spinner=getGenSpin(context)):null);

    int[] spinpos={-1};
    var touchtalk= getcheckbox(context,context.getString(R.string.talk_touch), Natives.gettouchtalk());
    var speakmessages= getcheckbox(context,context.getString(R.string.speakmessages), Natives.speakmessages());
    var speakalarms= getcheckbox(context,context.getString(R.string.speakalarms), Natives.speakalarms());
    var pro=getProfileSpinner(context);
    int curProfile=Natives.getProfile();
    pro.setSelection(curProfile);
    pro.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
    @Override
    public  void onItemSelected (AdapterView<?> parent, View view, int position, long id) {
        if(position!=curProfile) {
           Natives.setProfile(position);
           SuperGattCallback.initAlarmTalk();
           VoiceReadings.changed();
           if(overlayMode) {
               MainActivity.doonback();
               config(context);
               }
           else if(onProfileChange!=null) {
               onProfileChange.run();
               }
           }
        }
    @Override
    public  void onNothingSelected (AdapterView<?> parent) {

    } });
    if(android.os.Build.VERSION.SDK_INT >= minandroid) {
        spin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public  void onItemSelected (AdapterView<?> parent, View view, int position, long id) {
                {if(doLog) {Log.i(LOG_ID,"onItemSelected "+position);};};

                spinpos[0]=position;
                }
            @Override
            public  void onNothingSelected (AdapterView<?> parent) {

            } });
        spin.setAdapter(new RangeAdapter<Voice>(voiceChoice, context, voice -> {
                return getFriendlyVoiceName(voice);
                }));
        {if(doLog) {Log.i(LOG_ID,"voicepos="+voicepos);};};
        if(voicepos>=0&&voicepos<voiceChoice.size())
            spin.setSelection(voicepos);
        spinpos[0]=-1;
        }
    ViewGroup layout;
    var schedules=getbutton(context,R.string.schedules);

    if(isWearable) {
        int marg=(int)(width*.1f);
         Layout.getMargins(voicelabel).topMargin=marg;
         Layout.getMargins(cancel).leftMargin=marg;
         Layout.getMargins(test).rightMargin=marg;
         Layout.getMargins(separation).rightMargin=marg;
        var lay=new Layout(context,(l,w,h)-> {
            return new int[] {w,h};
            },

             new View[]{voicelabel},new View[]{spin},new View[]{active},new View[]{seplabel,separation}, new View[]{touchtalk},new View[]{ speakmessages},new View[]{speakalarms },new View[]{speedlabel},new View[]{speeds[1],speeds[0]},new View[]{pitchlabel},new View[]{pitchs[1],pitchs[0]},new View[]{mediasound},  new View[]{pro},new View[]{schedules},new View[]{cancel,test},new View[]{save});

        var scroll=new ScrollView(context);
        scroll.addView(lay);
        scroll.setFillViewport(true);
        scroll.setSmoothScrollingEnabled(false);
       scroll.setScrollbarFadingEnabled(true);
       scroll.setVerticalScrollBarEnabled(Applic.scrollbar);
        layout=scroll;
       }
    else {
        View[]  firstrow;
        if(android.os.Build.VERSION.SDK_INT >= minandroid) {
             firstrow=new View[]{active,seplabel,separation,voicelabel,spin};
             }
        else {
            var space=new Space(context);
            space.setMinimumWidth((int)(width*0.4));
            firstrow=new View[]{active,seplabel,separation,space};
          }
        var secondrow=new View[]{touchtalk, speakmessages, speakalarms };
        Layout.getMargins(cancel).leftMargin=Layout.getMargins(save).rightMargin=(int)(width*.05f);
        var helpview=getbutton(context,R.string.helpname);
        helpview.setOnClickListener(v-> help.help(R.string.talkhelp,context));
        layout= new Layout(context,(l,w,h)-> {
            return new int[] {w,h};
            },firstrow,secondrow,new View[]{speedlabel,speeds[1],speeds[0],pro},new View[]{pitchlabel,pitchs[1],pitchs[0],mediasound}, new View[]{cancel,helpview,schedules,test,save});
        }

    final var lay=layout;
    schedules.setOnClickListener(v->  {
        scheduleProfiles(context,lay);
    });
    layout.setBackgroundColor( Applic.backgroundcolor);
    cancel.setOnClickListener(v->  {
        if(onClose!=null)
            onClose.run();
        });
    Runnable getvalues=()-> {
        try {
            if (android.os.Build.VERSION.SDK_INT >= minandroid) {
                int pos=spinpos[0];
                if(pos>=0) {
                    voicepos=pos;
                    }
                  }
             var str = separation.getText().toString();
            if(str != null) {
                setSeparationMs(Math.max(1,Integer.parseInt(str))*1000L);
                }
            var speedstr=((EditText)speeds[1]).getText().toString();
            if(speedstr != null) {
                curspeed = str2float(speedstr);
                {if(doLog) {Log.i(LOG_ID,"speedstr: "+speedstr+" "+curspeed);};};
                }
            var pitchstr=((EditText)pitchs[1]).getText().toString();
            if(pitchstr != null) {
                curpitch = str2float(pitchstr);
                {if(doLog) {Log.i(LOG_ID,"pitchstr: "+pitchstr+" "+curpitch);};};
                }
            } catch(Throwable th) {
                Log.stack(LOG_ID,"parseInt",th);
                }

         };
    save.setOnClickListener(v->  {
        getvalues.run();

        // Same rationale as applyComposeSettings: record the persisted write itself, not just
        // its effect on the live flag, so a settings save is always attributable in a log.
        Log.e(LOG_ID,"legacy config save: speakGlucose="+active.isChecked()
                +" touchTalk="+touchtalk.isChecked()+" speakMessages="+speakmessages.isChecked()
                +" speakAlarms="+speakalarms.isChecked()+" speed="+curspeed+" pitch="+curpitch
                +" separationSeconds="+(cursep/1000L)+" selectedVoice="+voicepos);
        if(active.isChecked()||touchtalk.isChecked()||speakmessages.isChecked()||speakalarms.isChecked()) {
            SuperGattCallback.newtalker(context);
            SuperGattCallback.setDotalk(active.isChecked(),"legacy-dialog-save");
            settouchtalk(touchtalk.isChecked());
            Natives.setspeakmessages(speakmessages.isChecked());
            Natives.setspeakalarms(speakalarms.isChecked());
            }
        else {
            settouchtalk(false);
            Natives.setspeakmessages(false);
            Natives.setspeakalarms(false);
            SuperGattCallback.endtalk();
            }
        Natives.saveVoice(curspeed,curpitch,(int)(cursep/1000L),voicepos,SuperGattCallback.dotalk);
        if(SuperGattCallback.dotalk)
            VoiceReadings.markUsed(context);
        VoiceReadings.changed();

        if(onClose!=null)
            onClose.run();
        });
    test.setOnClickListener(v->  {
        var current = CurrentDisplaySource.resolveCurrent(Notify.glucosetimeout);
        var say=current!=null?GlucoseSpeech.format(context,current):context.getString(R.string.tts_missed_readings);
        getvalues.run();
        if(istalking()) {
            var talk=SuperGattCallback.talker;
            if(talk!=null) {
                talk.setvalues();
                talk.setvoice();
                talk.speak(say,getChimeBeforeGlucose(context));
                return;
                }
            }
        playchime=getChimeBeforeGlucose(context);
        playstring=say;
        SuperGattCallback.newtalker(context);
        });

    if(overlayMode) {
        var top=MainActivity.systembarTop;
        var left=MainActivity.systembarLeft;
        layout.setPadding(left+(int)(density*5.0),top,MainActivity.systembarRight+(int)(density*8.0),MainActivity.systembarBottom);
        context.lightBars(false);
        }
    else {
        int sidepad=(int)(density*8.0f);
        int toppad=(int)(density*4.0f);
        int bottompad=(int)(density*12.0f);
        layout.setPadding(sidepad,toppad,sidepad,bottompad);
        }

    final var trackedSpinner=spin;
    layout.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
        @Override
        public void onViewAttachedToWindow(View v) {
        }

        @Override
        public void onViewDetachedFromWindow(View v) {
            tk.glucodata.help.hidekeyboard(context);
            if(spinner==trackedSpinner) {
                spinner=null;
                }
        }
    });
    return layout;
    }

public static void config(MainActivity context) {
    if(!DontTalk) {
        final View layout=makeConfigView(context,true,()-> context.doonback(),null);
        MainActivity.setonback(()-> cleanupConfigOverlay(context,layout));
        context.addContentView(layout, new ViewGroup.LayoutParams(MATCH_PARENT,MATCH_PARENT));
        }
  }
}
/*
TODO
van EditText naar Slider
Hoe met test?
Probleem: veranderingen moeten eerst uitgevoerd zijn voordat test mogelijk is.
Mogelijkheden:
- 
*/
