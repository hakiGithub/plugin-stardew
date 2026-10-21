package com.gameplatform.plugin.stardew.secret;

import com.gameplatform.api.extension.AbstractExtension;
import com.gameplatform.plugin.extension.ExtensionClient;
import com.gameplatform.plugin.extension.ListOptions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 测试用的内存版 {@link ExtensionClient}。
 *
 * <p>实现本插件用到的全部方法；其余抛 {@link UnsupportedOperationException}，
 * 这样一旦生产代码开始依赖未实现的语义，测试会立刻暴露。
 */
public class InMemoryExtensionClient implements ExtensionClient {

    private final Map<String, AbstractExtension<?>> store = new LinkedHashMap<>();
    private int idSequence = 0;

    @Override
    public <T extends AbstractExtension<?>> void create(T extension) {
        String key = keyOf(extension.getClass(), extension.getName());
        if (store.containsKey(key)) {
            throw new IllegalStateException("重复的资源名：" + extension.getName());
        }
        extension.setId(String.valueOf(++idSequence));
        extension.setVersion(1);
        store.put(key, extension);
    }

    @Override
    public <T extends AbstractExtension<?>> void update(T extension) {
        String key = keyOf(extension.getClass(), extension.getName());
        AbstractExtension<?> current = store.get(key);
        if (current == null) {
            throw new IllegalStateException("资源不存在：" + extension.getName());
        }
        extension.setVersion(current.getVersion() + 1);
        store.put(key, extension);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends AbstractExtension<?>> Optional<T> get(Class<T> modelClass, String name) {
        return Optional.ofNullable((T) store.get(keyOf(modelClass, name)));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends AbstractExtension<?>> Optional<T> getById(Class<T> modelClass, String id) {
        return store.values().stream()
                .filter(e -> id.equals(e.getId()))
                .map(e -> (T) e)
                .findFirst();
    }

    @Override
    public <T extends AbstractExtension<?>> void delete(Class<T> modelClass, String name) {
        store.remove(keyOf(modelClass, name));
    }

    @Override
    public <T extends AbstractExtension<?>> void deleteById(Class<T> modelClass, String id) {
        store.entrySet().removeIf(e -> id.equals(e.getValue().getId()));
    }

    @Override
    public <T extends AbstractExtension<?>> T updateStatus(Class<T> modelClass, String name, String status) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T extends AbstractExtension<?>> T updateStatusById(Class<T> modelClass, String id, String status) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T extends AbstractExtension<?>> List<T> list(Class<T> modelClass, ListOptions opts) {
        throw new UnsupportedOperationException();
    }

    @Override
    public <T extends AbstractExtension<?>> List<T> listAll(Class<T> modelClass) {
        throw new UnsupportedOperationException();
    }

    @Override
    public long count(Class<? extends AbstractExtension<?>> modelClass, ListOptions opts) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Set<String> getManagedTables() {
        return Set.of();
    }

    /** 暴露 store 供断言「落库内容里没有明文」。 */
    public List<AbstractExtension<?>> allStored() {
        return new ArrayList<>(store.values());
    }

    private static String keyOf(Class<?> modelClass, String name) {
        return modelClass.getSimpleName() + "#" + name;
    }
}
