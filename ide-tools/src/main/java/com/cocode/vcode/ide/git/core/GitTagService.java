package com.cocode.vcode.ide.git.core;

import com.cocode.vcode.ide.core.platform.StoragePaths;
import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.git.model.TagItem;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.PushCommand;
import org.eclipse.jgit.api.TagCommand;
import org.eclipse.jgit.api.errors.CheckoutConflictException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevObject;
import org.eclipse.jgit.revwalk.RevTag;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Manages local and remote Git tags (list, create, delete, checkout, push, remote delete).
 */
final class GitTagService {

    private final GitRepoHandle handle;

    GitTagService(@NonNull GitRepoHandle handle) {
        this.handle = handle;
    }

    @NonNull
    List<TagItem> listTags() throws Exception {
        handle.acquireRead();
        try {
            Git git = handle.getGit();
            if (handle.isClosed() || git == null || git.getRepository() == null) {
                return Collections.emptyList();
            }
            Repository repo = git.getRepository();
            List<Ref> refs = git.tagList().call();
            if (refs.isEmpty()) {
                return Collections.emptyList();
            }
            List<TagItem> result = new ArrayList<>(refs.size());
            try (RevWalk walk = new RevWalk(repo)) {
                for (Ref ref : refs) {
                    String shortName = Repository.shortenRefName(ref.getName());
                    ObjectId id = ref.getObjectId();
                    if (id == null) continue;
                    RevObject obj = walk.parseAny(id);
                    if (obj instanceof RevTag) {
                        RevTag tag = (RevTag) obj;
                        RevObject peeled = walk.peel(tag);
                        PersonIdent tagger = tag.getTaggerIdent();
                        long ts = tagger != null ? tagger.getWhen().getTime() : 0L;
                        String taggerName = tagger != null ? tagger.getName() : "";
                        result.add(new TagItem(
                                shortName,
                                peeled.getName(),
                                true,
                                tag.getFullMessage().trim(),
                                taggerName,
                                ts
                        ));
                    } else if (obj instanceof RevCommit) {
                        RevCommit commit = (RevCommit) obj;
                        PersonIdent author = commit.getAuthorIdent();
                        long ts = author != null ? author.getWhen().getTime() : 0L;
                        String authorName = author != null ? author.getName() : "";
                        result.add(new TagItem(
                                shortName,
                                commit.getName(),
                                false,
                                "",
                                authorName,
                                ts
                        ));
                    } else {
                        result.add(new TagItem(shortName, id.getName(), false, "", "", 0L));
                    }
                }
            }
            result.sort(Comparator.comparingLong(TagItem::getTimestampMillis).reversed()
                    .thenComparing(TagItem::getName));
            return result;
        } finally {
            handle.releaseRead();
        }
    }

    void createTag(@NonNull String name,
                   @Nullable String targetSha,
                   boolean annotated,
                   @Nullable String message,
                   @Nullable String authorName,
                   @Nullable String authorEmail) throws Exception {
        String cleanName = name.trim();
        if (cleanName.isEmpty() || !Repository.isValidRefName("refs/tags/" + cleanName)) {
            throw new IllegalArgumentException("Invalid tag name: " + name);
        }
        handle.acquireWrite();
        try {
            handle.checkClosed();
            Git git = handle.getGit();
            Repository repo = git.getRepository();
            TagCommand cmd = git.tag().setName(cleanName).setAnnotated(annotated);
            if (targetSha != null && !targetSha.trim().isEmpty()) {
                ObjectId id = repo.resolve(targetSha.trim());
                if (id == null) {
                    throw new IllegalArgumentException("Target ref not found: " + targetSha);
                }
                try (RevWalk walk = new RevWalk(repo)) {
                    cmd.setObjectId(walk.parseAny(id));
                }
            }
            if (annotated) {
                cmd.setMessage(message != null ? message.trim() : "");
                if (authorName != null && !authorName.trim().isEmpty()
                        && authorEmail != null && !authorEmail.trim().isEmpty()) {
                    cmd.setTagger(new PersonIdent(authorName.trim(), authorEmail.trim()));
                }
            }
            cmd.call();
        } finally {
            handle.releaseWrite();
        }
    }

    void deleteTag(@NonNull String name) throws Exception {
        String cleanName = name.trim();
        handle.acquireWrite();
        try {
            handle.checkClosed();
            handle.getGit().tagDelete().setTags("refs/tags/" + cleanName).call();
        } finally {
            handle.releaseWrite();
        }
    }

    void checkoutTag(@NonNull String name) throws Exception {
        String cleanName = name.trim();
        File workTree = handle.resolveWorkTree();
        handle.pauseWatcher(workTree);
        try {
            handle.acquireWrite();
            try {
                handle.checkClosed();
                handle.getGit().checkout().setName("refs/tags/" + cleanName).call();
            } finally {
                handle.releaseWrite();
            }
            handle.notifyPostCheckout(cleanName);
        } catch (CheckoutConflictException e) {
            List<String> conflicts = e.getConflictingPaths() != null ? e.getConflictingPaths() : new ArrayList<>();
            throw new GitRepository.GitCheckoutConflictException(
                    "Checkout conflict with files: " + String.join(", ", conflicts), conflicts);
        } finally {
            handle.resumeWatcherSuppressingFlush(workTree);
        }
    }

    String pushTags(@NonNull String remoteName, @Nullable String pat, @Nullable String username) throws Exception {
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        Repository repo;
        String remoteUrl;
        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
            remoteUrl = repo.getConfig().getString("remote", remote, "url");
        } finally {
            handle.releaseRead();
        }

        Iterable<PushResult> results;
        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                PushCommand cmd = networkGit.push().setRemote(remote).setPushTags();
                applyAuth(cmd, remoteUrl, pat, username);
                results = cmd.call();
            }
        } finally {
            handle.releaseNetwork();
        }

        int pushed = 0;
        for (PushResult result : results) {
            for (RemoteRefUpdate update : result.getRemoteUpdates()) {
                if (update.getStatus() == RemoteRefUpdate.Status.OK) {
                    pushed++;
                }
            }
        }
        return pushed > 0 ? "Pushed " + pushed + " tag(s) to " + remote + "." : "All tags up to date.";
    }

    String deleteRemoteTag(@NonNull String remoteName,
                           @NonNull String tagName,
                           @Nullable String pat,
                           @Nullable String username) throws Exception {
        String remote = remoteName.trim().isEmpty() ? "origin" : remoteName.trim();
        String cleanTag = tagName.trim();
        Repository repo;
        String remoteUrl;
        handle.acquireRead();
        try {
            handle.checkClosed();
            repo = handle.getGit().getRepository();
            remoteUrl = repo.getConfig().getString("remote", remote, "url");
        } finally {
            handle.releaseRead();
        }

        handle.acquireNetwork();
        try {
            if (handle.isClosed()) {
                throw new IllegalStateException("Git repository is closed");
            }
            try (Git networkGit = new Git(repo)) {
                PushCommand cmd = networkGit.push()
                        .setRemote(remote)
                        .setRefSpecs(new RefSpec(":refs/tags/" + cleanTag));
                applyAuth(cmd, remoteUrl, pat, username);
                cmd.call();
            }
        } finally {
            handle.releaseNetwork();
        }
        return "Deleted tag '" + cleanTag + "' from " + remote + ".";
    }

    private static void applyAuth(PushCommand cmd,
                                  @Nullable String remoteUrl,
                                  @Nullable String pat,
                                  @Nullable String username) {
        if (remoteUrl != null && remoteUrl.startsWith("http")) {
            String user = (username != null && !username.trim().isEmpty())
                    ? username.trim()
                    : (pat != null && !pat.isEmpty() ? pat : "token");
            cmd.setCredentialsProvider(new UsernamePasswordCredentialsProvider(user, pat != null ? pat : ""));
        } else {
            cmd.setTransportConfigCallback(
                    SshKeyManager.getTransportConfigCallback(StoragePaths.Global.get().filesDir()));
        }
    }
}
