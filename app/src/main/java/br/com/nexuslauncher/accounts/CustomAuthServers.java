package br.com.nexuslauncher.accounts;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.net.URI;

/** Apenas cadastro local. Não autentica nem integra authlib ao jogo. */
public final class CustomAuthServers {
    private final SharedPreferences preferences;
    public CustomAuthServers(Context context) {
        preferences = context.getApplicationContext().getSharedPreferences("custom_auth_servers", Context.MODE_PRIVATE);
    }
    public JSONArray list() {
        try { return new JSONArray(preferences.getString("servers", "[]")); }
        catch (JSONException | ClassCastException e) { throw new IllegalStateException("Não foi possível ler os servidores salvos.", e); }
    }
    public synchronized void add(String name, String address) {
        name = name == null ? "" : name.trim();
        address = address == null ? "" : address.trim();
        if (name.length() < 1 || name.length() > 80) throw new IllegalArgumentException("Informe um nome de até 80 caracteres.");
        if (address.length() > 2048) throw new IllegalArgumentException("O endereço é longo demais.");
        try {
            URI uri = new URI(address);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || uri.getPort() > 65535) {
                throw new IllegalArgumentException("Use uma URL HTTPS válida, sem credenciais, parâmetros ou fragmento.");
            }
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("Informe uma URL HTTPS válida.");
        }
        try {
            JSONArray servers = list();
            for (int i = 0; i < servers.length(); i++) {
                JSONObject item = servers.getJSONObject(i);
                if (name.equalsIgnoreCase(item.getString("name")) || address.equalsIgnoreCase(item.getString("url")))
                    throw new IllegalArgumentException("Esse nome ou endereço já foi cadastrado.");
            }
            JSONObject entry = new JSONObject();
            entry.put("name", name);
            entry.put("url", address);
            servers.put(entry);
            if (!preferences.edit().putString("servers", servers.toString()).commit())
                throw new IllegalStateException("Não foi possível salvar o servidor.");
        } catch (JSONException e) { throw new IllegalStateException("Não foi possível processar os servidores salvos.", e); }
    }
}
