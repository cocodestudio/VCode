package com.cocode.vcode.ide.git.model;

/**
 * Immutable summary of a configured Git remote.
 */
public final class RemoteItem {

    private final String name;
    private final String fetchUrl;
    private final String pushUrl;

    public RemoteItem(String name, String fetchUrl, String pushUrl) {
        this.name = name != null ? name : "";
        this.fetchUrl = fetchUrl != null ? fetchUrl : "";
        this.pushUrl = pushUrl != null && !pushUrl.isEmpty() ? pushUrl : this.fetchUrl;
    }

    public String getName() {
        return name;
    }

    public String getFetchUrl() {
        return fetchUrl;
    }

    public String getPushUrl() {
        return pushUrl;
    }
}
