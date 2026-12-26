package wiki.chiu.micro.blog.adapter.out.storage;

import org.springframework.stereotype.Component;

import wiki.chiu.micro.blog.application.port.out.BlogAssetStorage;
import wiki.chiu.micro.common.rpc.storage.ImageStorageAdapter;
import wiki.chiu.micro.common.rpc.storage.ObjectStorageClient;

@Component
public class ObjectStorageBlogAssetAdapter extends ImageStorageAdapter implements BlogAssetStorage {

    public ObjectStorageBlogAssetAdapter(ObjectStorageClient storage) {
        super(storage);
    }
}
