package com.gameplatform.plugin.stardew.mods;

import com.gameplatform.plugin.service.FileAccessService;
import com.gameplatform.plugin.service.FileTransferProgressCallback;
import com.gameplatform.plugin.service.InstanceFileService;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于内存目录树的假文件服务。
 *
 * <p>只实现模组业务用到的方法。目录以「路径存在且是目录」表示，
 * 文件内容存在 {@code files} 里。
 */
public final class FakeInstanceFileService implements InstanceFileService {

    private final Map<String, String> files = new HashMap<>();
    private final List<String> directories = new ArrayList<>();

    public void addDirectory(String path) {
        directories.add(path);
    }

    public void addFile(String path, String content) {
        files.put(path, content);
    }

    public boolean hasFile(String path) {
        return files.containsKey(path);
    }

    @Override
    public List<FileAccessService.FileInfo> listFiles(long instanceId, String relativePath) {
        if (!directories.contains(relativePath) && !relativePath.isEmpty()) {
            throw new IllegalArgumentException("目录不存在：" + relativePath);
        }
        String prefix = relativePath.isEmpty() ? "" : relativePath + "/";
        List<FileAccessService.FileInfo> result = new ArrayList<>();

        // 收集直接子项
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String dir : directories) {
            collectChild(prefix, dir, seen, true);
        }
        for (String file : files.keySet()) {
            collectChild(prefix, file, seen, false);
        }

        for (String child : seen) {
            FileAccessService.FileInfo info = new FileAccessService.FileInfo();
            info.setName(child);
            info.setPath(prefix + child);
            boolean isDir = directories.contains(prefix + child);
            info.setDirectory(isDir);
            result.add(info);
        }
        return result;
    }

    private void collectChild(String prefix, String path, java.util.Set<String> out, boolean isDir) {
        if (!path.startsWith(prefix) || path.equals(prefix)) {
            return;
        }
        String rest = path.substring(prefix.length());
        int slash = rest.indexOf('/');
        if (slash < 0) {
            out.add(rest);
        }
    }

    @Override
    public String readTextFile(long instanceId, String relativePath) {
        String content = files.get(relativePath);
        if (content == null) {
            throw new IllegalArgumentException("文件不存在：" + relativePath);
        }
        return content;
    }

    @Override
    public String readTextFile(long instanceId, String relativePath, Charset charset) {
        return readTextFile(instanceId, relativePath);
    }

    @Override
    public void writeTextFile(long instanceId, String relativePath, String content) {
        files.put(relativePath, content);
    }

    @Override
    public void writeTextFile(long instanceId, String relativePath, String content, Charset charset) {
        writeTextFile(instanceId, relativePath, content);
    }

    @Override
    public boolean exists(long instanceId, String relativePath) {
        return files.containsKey(relativePath) || directories.contains(relativePath);
    }

    @Override
    public void deleteDirectory(long instanceId, String relativePath, boolean recursive) {
        directories.remove(relativePath);
        files.keySet().removeIf(p -> p.startsWith(relativePath + "/"));
    }

    @Override
    public FileAccessService.FileInfo getFileInfo(long instanceId, String relativePath) {
        throw new UnsupportedOperationException();
    }

    @Override
    public byte[] downloadFileToMemory(long instanceId, String relativePath) {
        throw new UnsupportedOperationException();
    }

    @Override
    public byte[] getFileBytes(long instanceId, String relativePath, long offset, long length) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void uploadLocalFile(long instanceId, String relativePath, String localPath,
                                FileTransferProgressCallback callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void downloadFile(long instanceId, String relativePath, String localPath,
                             FileTransferProgressCallback callback) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void deleteFile(long instanceId, String relativePath) {
        files.remove(relativePath);
    }

    @Override
    public void moveFile(long instanceId, String oldRelativePath, String newRelativePath) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void copyFile(long instanceId, String srcRelativePath, String dstRelativePath) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void createDirectory(long instanceId, String relativePath) {
        directories.add(relativePath);
    }

    @Override
    public void copyDirectory(long instanceId, String srcRelativePath, String dstRelativePath) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long tailFile(long instanceId, String relativePath, long offset, Charset charset,
                         java.util.function.Consumer<String> lineConsumer) {
        throw new UnsupportedOperationException();
    }

    @Override
    public String tailText(long instanceId, String relativePath, int lines, String filter, Charset charset) {
        String content = files.get(relativePath);
        if (content == null) {
            throw new IllegalArgumentException("文件不存在：" + relativePath);
        }
        String[] all = content.split("\r?\n", -1);
        int from = Math.max(0, all.length - lines);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < all.length; i++) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(all[i]);
        }
        return sb.toString();
    }

    @Override
    public String computeDigest(long instanceId, String relativePath, String algorithm) {
        throw new UnsupportedOperationException();
    }
}
