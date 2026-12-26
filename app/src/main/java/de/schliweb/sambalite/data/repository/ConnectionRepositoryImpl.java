/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.data.repository;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.util.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.inject.Inject;
import javax.inject.Singleton;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Implementation of ConnectionRepository that securely stores connection information using
 * EncryptedSharedPreferences.
 */
@Singleton
public class ConnectionRepositoryImpl implements ConnectionRepository {

  private final ConnectionStore store;

  @Inject
  public ConnectionRepositoryImpl(@NonNull Context context) {
    LogUtils.d("ConnectionRepositoryImpl", "Initializing ConnectionRepositoryImpl");
    this.store = ConnectionStore.open(context);
  }

  @Override
  public @Nullable SmbConnection saveConnection(@NonNull SmbConnection connection) {
    LogUtils.d("ConnectionRepositoryImpl", "Saving connection: " + connection.getName());
    List<SmbConnection> connections = getAllConnections();

    // Generate ID if it's a new connection
    int index = -1;
    if (connection.getId() == null || connection.getId().isEmpty()) {
      connection.setId(UUID.randomUUID().toString());
      LogUtils.d(
          "ConnectionRepositoryImpl", "Generated new ID for connection: " + connection.getId());
    } else {
      // Replace an existing connection with the same ID in place, so editing keeps its position
      LogUtils.d(
          "ConnectionRepositoryImpl",
          "Updating existing connection with ID: " + connection.getId());
      for (int i = 0; i < connections.size(); i++) {
        if (connection.getId().equals(connections.get(i).getId())) {
          index = i;
          break;
        }
      }
      connections.removeIf(c -> connection.getId().equals(c.getId()));
    }

    // Add new connections at the end, updated ones where they were
    if (index >= 0) {
      connections.add(index, connection);
    } else {
      connections.add(connection);
    }

    // Save the updated list
    saveConnectionsToPrefs(connections);
    LogUtils.i(
        "ConnectionRepositoryImpl", "Connection saved successfully: " + connection.getName());

    return connection;
  }

  @Override
  public @NonNull List<SmbConnection> getAllConnections() {
    LogUtils.d("ConnectionRepositoryImpl", "Getting all connections");
    String connectionsJson = store.read();
    if (connectionsJson == null) {
      connectionsJson = "[]";
    }

    try {
      JSONArray jsonArray = new JSONArray(connectionsJson);
      List<SmbConnection> connections = new ArrayList<>(jsonArray.length());

      for (int i = 0; i < jsonArray.length(); i++) {
        try {
          connections.add(jsonToConnection(jsonArray.getJSONObject(i)));
        } catch (JSONException e) {
          // One unreadable entry must not make all the others disappear (and be overwritten by
          // the next save)
          LogUtils.e("ConnectionRepositoryImpl", "Skipping unreadable connection " + i + ": " + e);
        }
      }

      LogUtils.d("ConnectionRepositoryImpl", "Retrieved " + connections.size() + " connections");
      return connections;
    } catch (JSONException e) {
      // Return empty list in case of error
      LogUtils.e("ConnectionRepositoryImpl", "Error parsing connections JSON: " + e.getMessage());
      return new ArrayList<>();
    }
  }

  @Override
  public boolean deleteConnection(@NonNull String id) {
    LogUtils.d("ConnectionRepositoryImpl", "Deleting connection with ID: " + id);
    List<SmbConnection> connections = getAllConnections();
    boolean removed = connections.removeIf(c -> c.getId().equals(id));

    if (removed) {
      LogUtils.i("ConnectionRepositoryImpl", "Connection deleted successfully: " + id);
      saveConnectionsToPrefs(connections);
    } else {
      LogUtils.w("ConnectionRepositoryImpl", "Connection not found for deletion: " + id);
    }

    return removed;
  }

  /** Saves the list of connections to SharedPreferences. */
  private void saveConnectionsToPrefs(List<SmbConnection> connections) {
    LogUtils.d(
        "ConnectionRepositoryImpl", "Saving " + connections.size() + " connections to preferences");
    try {
      JSONArray jsonArray = new JSONArray();

      for (SmbConnection connection : connections) {
        JSONObject jsonObject = connectionToJson(connection);
        jsonArray.put(jsonObject);
      }

      store.write(jsonArray.toString());
      LogUtils.d("ConnectionRepositoryImpl", "Connections saved successfully to preferences");
    } catch (JSONException e) {
      LogUtils.e(
          "ConnectionRepositoryImpl", "Error saving connections to preferences: " + e.getMessage());
    }
  }

  /** Converts a SmbConnection to a JSONObject. */
  private JSONObject connectionToJson(SmbConnection connection) throws JSONException {
    JSONObject jsonObject = new JSONObject();
    jsonObject.put("id", connection.getId());
    jsonObject.put("name", connection.getName());
    jsonObject.put("server", connection.getServer());
    jsonObject.put("port", connection.getPort());
    jsonObject.put("share", connection.getShare());
    jsonObject.put("initialPath", connection.getInitialPath());
    jsonObject.put("username", connection.getUsername());
    jsonObject.put("password", connection.getPassword());
    jsonObject.put("domain", connection.getDomain());
    // Persist security flags (defaults false if absent)
    jsonObject.put("encryptData", connection.isEncryptData());
    jsonObject.put("signingRequired", connection.isSigningRequired());
    jsonObject.put("asyncTransport", connection.isAsyncTransport());
    jsonObject.put("credentialsRequired", connection.isCredentialsRequired());
    return jsonObject;
  }

  /** Converts a JSONObject to a SmbConnection. */
  private SmbConnection jsonToConnection(JSONObject jsonObject) throws JSONException {
    SmbConnection connection = new SmbConnection();
    connection.setId(jsonObject.getString("id"));
    connection.setName(jsonObject.getString("name"));
    connection.setServer(jsonObject.getString("server"));
    connection.setPort(jsonObject.optInt("port", SmbConnection.DEFAULT_PORT));
    connection.setShare(jsonObject.optString("share", ""));
    connection.setInitialPath(jsonObject.optString("initialPath", ""));
    connection.setUsername(jsonObject.optString("username", ""));
    connection.setPassword(jsonObject.optString("password", ""));
    connection.setDomain(jsonObject.optString("domain", ""));
    // Read security flags with defaults for backward compatibility
    connection.setEncryptData(jsonObject.optBoolean("encryptData", false));
    connection.setSigningRequired(jsonObject.optBoolean("signingRequired", false));
    connection.setAsyncTransport(jsonObject.optBoolean("asyncTransport", false));
    connection.setCredentialsRequired(jsonObject.optBoolean("credentialsRequired", false));
    return connection;
  }
}
