package br.com.nexuslauncher.accounts.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.os.Handler;
import android.os.Looper;
import br.com.nexuslauncher.accounts.ely.ElyByAuthClient;
import br.com.nexuslauncher.accounts.ely.ElyByException;
import br.com.nexuslauncher.accounts.ely.ElyBySessionStore;
import br.com.nexuslauncher.accounts.microsoft.MicrosoftAccountStore;
import br.com.nexuslauncher.accounts.microsoft.MicrosoftMinecraftAuthenticator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Lifecycle-bound Android UI for device-code Microsoft and Ely.by sign-in. */
public final class AccountSignInUi {
    private static final int WHITE=Color.rgb(242,246,250), MUTED=Color.rgb(157,166,178), ACCENT=Color.rgb(137,213,246), CARD=Color.rgb(24,27,34);
    private final Activity activity;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"nexus-account-auth");t.setDaemon(true);return t;});
    private final MicrosoftAccountStore microsoftStore;
    private final ElyBySessionStore elyStore;
    private LinearLayout panel;
    private TextView status;
    private Button msButton,elyButton;
    private Future<?> operation;
    private boolean closed=false,busy=false;
    private char[] pendingPassword;
    private String pendingUser;
    private String pendingClientToken;
    private AlertDialog deviceDialog;

    public AccountSignInUi(Activity activity) { this.activity=activity; microsoftStore=new MicrosoftAccountStore(activity); elyStore=new ElyBySessionStore(activity); }

    /** Add the online account controls and summary to the supplied Accounts-page column. */
    public View createView(ViewGroup parent) {
        panel=new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(16),dp(13),dp(16),dp(13)); panel.setBackgroundColor(CARD);
        TextView title=text("CONTAS ONLINE",18,WHITE,true); panel.addView(title,match());
        panel.addView(text("Microsoft usa código de dispositivo (sem senha no launcher). Ely.by aceita autenticação em duas etapas.",12,MUTED,false),match());
        status=text(summary(),12,ACCENT,true); status.setPadding(0,dp(7),0,dp(4)); panel.addView(status,match());
        msButton=button("Entrar com Microsoft"); msButton.setOnClickListener(v->askMicrosoftClientId()); panel.addView(msButton,match());
        elyButton=button("Entrar com Ely.by"); elyButton.setOnClickListener(v->showElyCredentials()); LinearLayout.LayoutParams ep=match(); ep.topMargin=dp(5); panel.addView(elyButton,ep);
        TextView note=text("As sessões ficam cifradas com Android Keystore. Login ainda não conecta o perfil ao jogo, que não está implementado.",10,MUTED,false); note.setPadding(0,dp(7),0,0); panel.addView(note,match());
        return panel;
    }
    private String summary(){
        String ms=""; try { String name=microsoftStore.getProfileName(); if(!name.isEmpty()) ms="Microsoft: "+name; } catch(RuntimeException ignored){}
        String ely=""; try { ElyByAuthClient.Session session=elyStore.load(); if(session!=null) ely="Ely.by: "+session.profile.name; } catch(ElyByException ignored){}
        if(!ms.isEmpty()&&!ely.isEmpty())return ms+"  ·  "+ely;
        if(!ms.isEmpty())return ms; if(!ely.isEmpty())return ely; return "Nenhuma conta online conectada.";
    }
    private void askMicrosoftClientId(){
        if(closed||busy)return;
        android.content.SharedPreferences prefs=activity.getSharedPreferences("nexus_launcher_preferences",Activity.MODE_PRIVATE);
        EditText input=new EditText(activity); input.setSingleLine(true); input.setHint("00000000-0000-0000-0000-000000000000"); input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD); input.setText(prefs.getString("microsoft_public_client_id",""));
        LinearLayout holder=new LinearLayout(activity); holder.setPadding(dp(20),dp(2),dp(20),0); holder.addView(input,match());
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("Microsoft · client ID público").setMessage("Informe o Application (client) ID público do seu registro Microsoft Entra, configurado como aplicativo público/nativo com contas pessoais e fluxo de código de dispositivo. Não use client secret.").setView(holder).setPositiveButton("Continuar",null).setNegativeButton("Cancelar",null).create();
        dialog.setOnShowListener(x->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String id=input.getText().toString().trim(); try { new MicrosoftMinecraftAuthenticator(id); } catch(IllegalArgumentException e){input.setError(e.getMessage());return;} prefs.edit().putString("microsoft_public_client_id",id).apply();dialog.dismiss();beginMicrosoft(id);})); dialog.show();
    }
    private void beginMicrosoft(String clientId){
        start("Iniciando autorização Microsoft…");
        run(()->{MicrosoftMinecraftAuthenticator auth=new MicrosoftMinecraftAuthenticator(clientId); MicrosoftMinecraftAuthenticator.DeviceCode code=auth.beginDeviceAuthorization(); ui(()->showDeviceCode(auth,code));},e->finishError("Microsoft",e));
    }
    private void showDeviceCode(MicrosoftMinecraftAuthenticator auth,MicrosoftMinecraftAuthenticator.DeviceCode code){
        if(!alive())return; busy=false; setButtons();
        LinearLayout body=new LinearLayout(activity); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(22),dp(8),dp(22),0);
        TextView instructions=text("No navegador, abra o endereço abaixo e digite este código:",13,WHITE,false); body.addView(instructions,match());
        TextView userCode=text(code.getUserCode(),25,ACCENT,true); userCode.setGravity(Gravity.CENTER); userCode.setTextIsSelectable(true); userCode.setPadding(0,dp(9),0,dp(9)); body.addView(userCode,match());
        TextView link=text(code.getVerificationUri(),12,WHITE,false); link.setTextIsSelectable(true); body.addView(link,match());
        deviceDialog=new AlertDialog.Builder(activity).setTitle("Autorizar conta Microsoft").setView(body).setNegativeButton("Cancelar",(d,w)->clearDeviceCode()).setNeutralButton("Abrir navegador",null).setPositiveButton("Já autorizei",null).create();
        deviceDialog.setOnDismissListener(d->{if(deviceDialog==d)deviceDialog=null;});
        deviceDialog.setOnShowListener(x->{deviceDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{try{Intent intent=new Intent(Intent.ACTION_VIEW,Uri.parse(code.getVerificationUri()));activity.startActivity(intent);}catch(Exception e){toast("Não foi possível abrir o navegador. Digite o endereço manualmente.");}});deviceDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{deviceDialog.dismiss();start("Aguardando confirmação Microsoft…");run(()->{MicrosoftMinecraftAuthenticator.MinecraftAccount account=auth.authenticate(code);microsoftStore.save(account);ui(()->finishSuccess("Microsoft",account.getUsername()+ (account.hasJavaEntitlement()?" · Java disponível":" · propriedade/entitlement não confirmada")));},e->finishError("Microsoft",e));});}); deviceDialog.show();
    }
    private void clearDeviceCode(){deviceDialog=null;}
    private void showElyCredentials(){
        if(closed||busy)return;
        EditText user=new EditText(activity); user.setSingleLine(true); user.setHint("E-mail ou usuário Ely.by"); user.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText password=new EditText(activity); password.setSingleLine(true); password.setHint("Senha"); password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout fields=new LinearLayout(activity); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(20),dp(2),dp(20),0); fields.addView(user,match()); fields.addView(password,match());
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("Entrar com Ely.by").setMessage("A senha é enviada somente ao serviço oficial Ely.by por HTTPS; não a reutilize em servidores personalizados.").setView(fields).setPositiveButton("Entrar",null).setNegativeButton("Cancelar",null).create();
        dialog.setOnShowListener(x->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String username=user.getText().toString().trim(); char[] secret=new char[password.length()]; password.getText().getChars(0,password.length(),secret,0); password.setText(""); if(username.isEmpty()||secret.length==0){wipe(secret);user.setError(username.isEmpty()?"Informe seu usuário ou e-mail.":null);if(secret.length==0)password.setError("Informe sua senha.");return;} dialog.dismiss(); pendingUser=username; pendingPassword=secret; pendingClientToken=ElyByAuthClient.newClientToken(); authenticateEly(null);})); dialog.show();
    }
    private void authenticateEly(String totp){
        if(pendingPassword==null){toast("A senha não está mais disponível; inicie o login novamente.");return;}
        start(totp==null?"Autenticando Ely.by…":"Verificando código Ely.by…");
        run(()->{ElyByAuthClient client=new ElyByAuthClient(); ElyByAuthClient.AuthResult result=client.authenticate(pendingUser,pendingPassword,totp,pendingClientToken); if(result.isTwoFactorRequired()){ui(()->promptTotp());return;} elyStore.save(result.getSession());wipePending();ui(()->finishSuccess("Ely.by",result.getSession().profile.name));},e->{wipePending();finishError("Ely.by",e);});
    }
    private void promptTotp(){
        if(!alive()) {wipePending();return;} wipePassword(); busy=false; setButtons();
        EditText password=new EditText(activity); password.setSingleLine(true); password.setHint("Senha Ely.by"); password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText code=new EditText(activity); code.setSingleLine(true); code.setHint("Código de autenticação"); code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        LinearLayout holder=new LinearLayout(activity); holder.setOrientation(LinearLayout.VERTICAL); holder.setPadding(dp(20),dp(4),dp(20),0); holder.addView(password,match()); holder.addView(code,match());
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle("Verificação em duas etapas").setMessage("Digite novamente a senha e o código temporário. A senha foi descartada após o primeiro desafio.").setView(holder).setPositiveButton("Verificar",null).setNegativeButton("Cancelar",(d,w)->wipePending()).create();
        dialog.setOnShowListener(x->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String otp=code.getText().toString().trim(); char[] secret=new char[password.length()]; password.getText().getChars(0,password.length(),secret,0); password.setText(""); if(otp.isEmpty()||secret.length==0){wipe(secret);if(otp.isEmpty())code.setError("Informe o código.");if(secret.length==0)password.setError("Informe sua senha.");return;} pendingPassword=secret; dialog.dismiss(); authenticateEly(otp);})); dialog.show();
    }
    private void start(String message){if(!alive())return;busy=true;if(status!=null)status.setText(message);setButtons();}
    private void run(CheckedTask task,Failure failure){
        operation=worker.submit(()->{try{task.run();}catch(Exception e){ui(()->failure.fail(e));}catch(Throwable t){ui(()->failure.fail(new Exception("Falha inesperada durante a autenticação.")));}});
    }
    private void finishError(String provider,Exception error){
        String message=error.getMessage(); if(message==null||message.trim().isEmpty())message="Falha de autenticação. Tente novamente.";
        final String safe=message; ui(()->{if(!alive())return;busy=false;status.setText(provider+": "+safe);setButtons();new AlertDialog.Builder(activity).setTitle("Falha no login "+provider).setMessage(safe).setPositiveButton("OK",null).show();});
    }
    private void finishSuccess(String provider,String detail){if(!alive())return;busy=false; status.setText(provider+" conectado: "+detail);setButtons();toast("Login "+provider+" concluído. O jogo ainda não usa esta sessão.");}
    private void setButtons(){if(msButton!=null)msButton.setEnabled(!busy&&!closed);if(elyButton!=null)elyButton.setEnabled(!busy&&!closed);}
    private void ui(Runnable action){main.post(()->{if(alive())action.run();});}
    private boolean alive(){return !closed&&!activity.isFinishing()&&!activity.isDestroyed();}
    private void toast(String message){if(alive())Toast.makeText(activity,message,Toast.LENGTH_LONG).show();}
    private void wipePassword(){wipe(pendingPassword);pendingPassword=null;}
    private void wipePending(){wipePassword();pendingUser=null;pendingClientToken=null;}
    private static void wipe(char[] value){if(value!=null)java.util.Arrays.fill(value,'\0');}
    public void close(){closed=true;if(operation!=null)operation.cancel(true);worker.shutdownNow();main.removeCallbacksAndMessages(null);wipePending();if(deviceDialog!=null&&deviceDialog.isShowing())deviceDialog.dismiss();deviceDialog=null;}
    private TextView text(String value,int size,int color,boolean bold){TextView t=new TextView(activity);t.setText(value);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private Button button(String value){Button b=new Button(activity);b.setText(value);b.setTextColor(WHITE);b.setTextSize(13);b.setAllCaps(false);b.setMinHeight(dp(44));b.setBackgroundColor(Color.rgb(43,47,55));return b;}
    private LinearLayout.LayoutParams match(){return new LinearLayout.LayoutParams(-1,-2);}
    private int dp(int v){return (int)(v*activity.getResources().getDisplayMetrics().density+0.5f);}
    private interface CheckedTask{void run()throws Exception;} private interface Failure{void fail(Exception e);}
}
