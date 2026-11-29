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
import br.com.nexuslauncher.accounts.microsoft.MicrosoftAuthorizationCodePkce;
import br.com.nexuslauncher.accounts.microsoft.MicrosoftMinecraftAuthenticator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Lifecycle-bound Android UI for browser-based Microsoft PKCE and Ely.by sign-in. */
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
    private MicrosoftAuthorizationCodePkce microsoftPkce;
    private boolean microsoftBrowserOpened=false,microsoftCallbackProcessing=false;

    public AccountSignInUi(Activity activity) { this.activity=activity; microsoftStore=new MicrosoftAccountStore(activity); elyStore=new ElyBySessionStore(activity); }

    /** Add the online account controls and summary to the supplied Accounts-page column. */
    public View createView(ViewGroup parent) {
        panel=new LinearLayout(activity); panel.setOrientation(LinearLayout.VERTICAL); panel.setPadding(dp(16),dp(13),dp(16),dp(13)); panel.setBackgroundColor(CARD);
        TextView title=text("CONTAS ONLINE",18,WHITE,true); panel.addView(title,match());
        panel.addView(text("Microsoft abre o login oficial no navegador com PKCE; nenhuma senha é digitada no launcher. Ely.by aceita autenticação em duas etapas.",12,MUTED,false),match());
        status=text(summary(),12,ACCENT,true); status.setPadding(0,dp(7),0,dp(4)); panel.addView(status,match());
        msButton=button("Entrar com Microsoft"); msButton.setOnClickListener(v->startConfiguredMicrosoftLogin()); panel.addView(msButton,match());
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
    private void startConfiguredMicrosoftLogin(){
        if(closed||busy)return;
        String clientId=activity.getString(br.com.nexuslauncher.R.string.microsoft_public_client_id).trim();
        String redirectUri=activity.getString(br.com.nexuslauncher.R.string.microsoft_redirect_uri).trim();
        if(clientId.isEmpty()||redirectUri.isEmpty()){
            new AlertDialog.Builder(activity).setTitle("Login Microsoft indisponível")
                    .setMessage("O desenvolvedor do Nexus Launcher ainda não configurou o login Microsoft (client ID e redirect Android do Microsoft Entra). Nenhum dado precisa ser informado por você.")
                    .setPositiveButton("OK",null).show();
            return;
        }
        try {
            new MicrosoftAuthorizationCodePkce(clientId,redirectUri);
            Uri parsed=Uri.parse(redirectUri);
            if(!activity.getPackageName().equals(parsed.getHost()))throw new IllegalArgumentException("Redirect não corresponde ao pacote do app.");
            beginMicrosoft(clientId,redirectUri);
        } catch(IllegalArgumentException e) {
            new AlertDialog.Builder(activity).setTitle("Login Microsoft indisponível")
                    .setMessage("A configuração Microsoft do launcher é inválida. O desenvolvedor precisa corrigir o client ID ou o redirect registrado no Microsoft Entra.")
                    .setPositiveButton("OK",null).show();
        }
    }
    private void beginMicrosoft(String clientId,String redirectUri){
        start("Preparando login Microsoft seguro…");
        MicrosoftAuthorizationCodePkce flow;
        try { flow=new MicrosoftAuthorizationCodePkce(clientId,redirectUri); microsoftPkce=flow; }
        catch(IllegalArgumentException e){finishError("Microsoft",e);return;}
        run(()->{MicrosoftAuthorizationCodePkce.AuthorizationRequest request=flow.createAuthorizationRequest();ui(()->openAuthorizationPage(request.getAuthorizationUrl(),flow));},e->{flow.cancelPendingSignIn();microsoftPkce=null;finishError("Microsoft",e);});
    }
    private void openAuthorizationPage(String url,MicrosoftAuthorizationCodePkce flow){
        if(!alive())return;
        try {
            Intent tab=new Intent(Intent.ACTION_VIEW,Uri.parse(url));
            android.os.Bundle extras=new android.os.Bundle(); extras.putBinder("android.support.customtabs.extra.SESSION",null); extras.putInt("android.support.customtabs.extra.TOOLBAR_COLOR",Color.rgb(24,27,34)); tab.putExtras(extras);
            activity.startActivity(tab);
            microsoftBrowserOpened=true;
            if(status!=null)status.setText("Conclua o login na página oficial da Microsoft e volte ao launcher…");
        } catch(Exception customTabError){
            try { activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url))); microsoftBrowserOpened=true; if(status!=null)status.setText("Conclua o login no navegador oficial da Microsoft…"); }
            catch(Exception browserError){flow.cancelPendingSignIn();microsoftPkce=null;finishError("Microsoft",new Exception("Não foi possível abrir navegador para o login Microsoft."));}
        }
    }
    /** Receives only the registered msauth app redirect; PKCE validates the exact URI and state. */
    public boolean handleMicrosoftCallback(Intent intent){
        if(intent==null||intent.getData()==null)return false;
        Uri data=intent.getData();
        if(!"msauth".equalsIgnoreCase(data.getScheme())||!activity.getPackageName().equals(data.getHost()))return false;
        MicrosoftAuthorizationCodePkce flow=microsoftPkce;
        if(flow==null){if(alive()){if(status!=null)status.setText("Retorno Microsoft sem uma tentativa ativa. Inicie o login novamente.");setButtons();}return true;}
        microsoftBrowserOpened=false; microsoftCallbackProcessing=true;
        start("Validando retorno seguro da Microsoft…");
        run(()->{MicrosoftMinecraftAuthenticator.MinecraftAccount account=flow.completeSignIn(data.toString());microsoftStore.save(account);if(microsoftPkce==flow)microsoftPkce=null;ui(()->finishSuccess("Microsoft",account.getUsername()+(account.hasJavaEntitlement()?" · Java disponível":" · propriedade/entitlement não confirmada")));},e->{flow.cancelPendingSignIn();if(microsoftPkce==flow)microsoftPkce=null;finishError("Microsoft",e);});
        return true;
    }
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
    public void onHostResumed(){if(!microsoftBrowserOpened||microsoftCallbackProcessing)return;microsoftBrowserOpened=false;if(microsoftPkce!=null)microsoftPkce.cancelPendingSignIn();microsoftPkce=null;if(alive()){busy=false;if(status!=null)status.setText("Login Microsoft interrompido. Toque para tentar novamente.");setButtons();}}
    private void start(String message){if(!alive())return;busy=true;if(status!=null)status.setText(message);setButtons();}
    private void run(CheckedTask task,Failure failure){
        operation=worker.submit(()->{try{task.run();}catch(Exception e){ui(()->failure.fail(e));}catch(Throwable t){ui(()->failure.fail(new Exception("Falha inesperada durante a autenticação.")));}});
    }
    private void finishError(String provider,Exception error){
        String message=error.getMessage(); if(message==null||message.trim().isEmpty())message="Falha de autenticação. Tente novamente.";
        final String safe=message; ui(()->{if(!alive())return;microsoftCallbackProcessing=false;busy=false;status.setText(provider+": "+safe);setButtons();new AlertDialog.Builder(activity).setTitle("Falha no login "+provider).setMessage(safe).setPositiveButton("OK",null).show();});
    }
    private void finishSuccess(String provider,String detail){if(!alive())return;microsoftCallbackProcessing=false;busy=false; status.setText(provider+" conectado: "+detail);setButtons();toast("Login "+provider+" concluído. O jogo ainda não usa esta sessão.");}
    private void setButtons(){if(msButton!=null)msButton.setEnabled(!busy&&!closed);if(elyButton!=null)elyButton.setEnabled(!busy&&!closed);}
    private void ui(Runnable action){main.post(()->{if(alive())action.run();});}
    private boolean alive(){return !closed&&!activity.isFinishing()&&!activity.isDestroyed();}
    private void toast(String message){if(alive())Toast.makeText(activity,message,Toast.LENGTH_LONG).show();}
    private void wipePassword(){wipe(pendingPassword);pendingPassword=null;}
    private void wipePending(){wipePassword();pendingUser=null;pendingClientToken=null;}
    private static void wipe(char[] value){if(value!=null)java.util.Arrays.fill(value,'\0');}
    public void close(){closed=true;if(operation!=null)operation.cancel(true);worker.shutdownNow();main.removeCallbacksAndMessages(null);wipePending();if(microsoftPkce!=null)microsoftPkce.cancelPendingSignIn();microsoftPkce=null;if(deviceDialog!=null&&deviceDialog.isShowing())deviceDialog.dismiss();deviceDialog=null;}
    private TextView text(String value,int size,int color,boolean bold){TextView t=new TextView(activity);t.setText(value);t.setTextSize(size);t.setTextColor(color);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;}
    private Button button(String value){Button b=new Button(activity);b.setText(value);b.setTextColor(WHITE);b.setTextSize(13);b.setAllCaps(false);b.setMinHeight(dp(44));b.setBackgroundColor(Color.rgb(43,47,55));return b;}
    private LinearLayout.LayoutParams match(){return new LinearLayout.LayoutParams(-1,-2);}
    private int dp(int v){return (int)(v*activity.getResources().getDisplayMetrics().density+0.5f);}
    private interface CheckedTask{void run()throws Exception;} private interface Failure{void fail(Exception e);}
}
