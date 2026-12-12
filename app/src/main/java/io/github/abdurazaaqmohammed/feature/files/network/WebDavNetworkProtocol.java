package io.github.abdurazaaqmohammed.feature.files.network;

import java.io.IOException;

import io.github.abdurazaaqmohammed.MPManager.R;
import okhttp3.HttpUrl;

/** WebDAV over HTTP(S): a collection URL plus optional basic-auth credentials. */
final class WebDavNetworkProtocol implements NetworkProtocol {

    static final String ID = "webdav";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int labelRes() {
        return R.string.webdav_client;
    }

    @Override
    public int addressHintRes() {
        return R.string.network_webdav_address;
    }

    @Override
    public int helpRes() {
        return R.string.network_webdav_help;
    }

    @Override
    public void validate(NetworkProfile profile) {
        HttpUrl url = HttpUrl.get(profile.address);
        if (!url.username().isEmpty() || !url.password().isEmpty()
                || url.query() != null || url.fragment() != null) {
            throw new IllegalArgumentException(
                    "Enter an HTTP(S) collection URL without credentials, query or fragment");
        }
        // A copy from a terminal or password manager often keeps a trailing
        // space or newline; that alone turns a valid password into HTTP 401.
        if (!profile.username.equals(profile.username.trim())
                || !profile.password.equals(profile.password.trim())) {
            throw new IllegalArgumentException("The username or password starts or ends with a space."
                    + " Re-enter both without surrounding spaces or line breaks");
        }
    }

    @Override
    public RemoteClient connect(NetworkProfile profile) throws IOException {
        return new WebDavClient(profile.address, profile.username, profile.password);
    }

    @Override
    public String canonicalAddress(NetworkProfile profile) {
        HttpUrl url = HttpUrl.get(profile.address);
        return url.newBuilder().encodedPath(url.encodedPath().endsWith("/")
                ? url.encodedPath() : url.encodedPath() + "/").build().toString();
    }
}
