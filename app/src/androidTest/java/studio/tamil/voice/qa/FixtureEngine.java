package studio.tamil.voice.qa;

import android.media.AudioFormat;
import android.speech.tts.*;
import java.util.*;

/** Only packaged in the instrumentation APK. A short PCM fixture tests the Android TTS binder contract. */
public final class FixtureEngine extends TextToSpeechService {
    public String[] onGetLanguage(){return new String[]{"tam","IND",""};}
    public int onIsLanguageAvailable(String l,String c,String v){return ("tam".equals(l)||"eng".equals(l))?TextToSpeech.LANG_COUNTRY_AVAILABLE:TextToSpeech.LANG_NOT_SUPPORTED;}
    public int onLoadLanguage(String l,String c,String v){return onIsLanguageAvailable(l,c,v);}
    public List<Voice> onGetVoices(){
        return Arrays.asList(voice("ta-IN"),voice("en-IN"));
    }
    private Voice voice(String tag){return new Voice(tag,Locale.forLanguageTag(tag),Voice.QUALITY_NORMAL,Voice.LATENCY_NORMAL,false,Collections.emptySet());}
    public int onIsValidVoiceName(String name){return ("ta-IN".equals(name)||"en-IN".equals(name))?TextToSpeech.SUCCESS:TextToSpeech.ERROR;}
    public int onLoadVoice(String name){return onIsValidVoiceName(name);}
    public String onGetDefaultVoiceNameFor(String l,String c,String v){return "tam".equals(l)?"ta-IN":"en-IN";}
    public void onStop(){}
    public void onSynthesizeText(SynthesisRequest req,SynthesisCallback cb){
        if(cb.start(16000,AudioFormat.ENCODING_PCM_16BIT,1)!=TextToSpeech.SUCCESS)return;
        byte[] pcm=new byte[Math.min(cb.getMaxBufferSize(),2048)];
        for(int i=0;i<24;i++)if(cb.audioAvailable(pcm,0,pcm.length)!=TextToSpeech.SUCCESS)return;
        cb.done();
    }
}
