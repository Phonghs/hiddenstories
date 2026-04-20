package com.hiddenstories.hiddenstoriespipeline.service.youtube;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp;
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver;
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow;
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.store.FileDataStoreFactory;
import com.google.api.services.youtube.YouTubeScopes;
import com.hiddenstories.hiddenstoriespipeline.config.YouTubeConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * One-time interactive OAuth 2.0 setup for YouTube.
 *
 * First run: opens the user's browser to consent. Tokens are cached under
 * {tokens-dir}; all future runs reuse the refresh token and never open
 * a browser again.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YouTubeAuthService {

    private final YouTubeConfig cfg;

    private static final List<String> SCOPES = List.of(
            YouTubeScopes.YOUTUBE_UPLOAD,
            YouTubeScopes.YOUTUBE_READONLY);

    private static final GsonFactory JSON = GsonFactory.getDefaultInstance();

    /**
     * Returns an authorized Credential. On first run this will block on a
     * browser-based consent screen, so only call from a human-initiated flow
     * (a controller endpoint, or manual first run), never from the @Async
     * pipeline thread without a one-time bootstrap.
     */
    public Credential authorize() throws IOException, GeneralSecurityException {
        Path creds = Path.of(cfg.getCredentialsFile());
        if (!Files.exists(creds)) {
            throw new IOException("Missing OAuth client secret at " + creds
                    + " — see setup guide in config/README_YOUTUBE.md");
        }

        NetHttpTransport httpTransport = GoogleNetHttpTransport.newTrustedTransport();

        GoogleClientSecrets clientSecrets;
        try (BufferedReader in = new BufferedReader(new FileReader(creds.toFile()))) {
            clientSecrets = GoogleClientSecrets.load(JSON, in);
        }

        Path tokensDir = Path.of(cfg.getTokensDir());
        Files.createDirectories(tokensDir);

        GoogleAuthorizationCodeFlow flow = new GoogleAuthorizationCodeFlow.Builder(
                httpTransport, JSON, clientSecrets, SCOPES)
                .setDataStoreFactory(new FileDataStoreFactory(tokensDir.toFile()))
                .setAccessType("offline")
                .build();

        // Port 0 = OS-assigned free port; avoids clashes with Spring's 8080.
        LocalServerReceiver receiver = new LocalServerReceiver.Builder()
                .setPort(8089)
                .build();

        Credential credential = new AuthorizationCodeInstalledApp(flow, receiver)
                .authorize("user");

        log.info("YouTube OAuth ready — refresh token cached in {}", tokensDir);
        return credential;
    }
}
