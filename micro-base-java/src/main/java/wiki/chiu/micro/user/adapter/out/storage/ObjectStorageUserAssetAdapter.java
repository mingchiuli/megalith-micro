package wiki.chiu.micro.user.adapter.out.storage;

import org.springframework.stereotype.Component;

import wiki.chiu.micro.common.rpc.storage.ImageStorageAdapter;
import wiki.chiu.micro.common.rpc.storage.ObjectStorageClient;
import wiki.chiu.micro.user.application.port.out.UserAssetStorage;

@Component
public class ObjectStorageUserAssetAdapter extends ImageStorageAdapter implements UserAssetStorage {

    public ObjectStorageUserAssetAdapter(ObjectStorageClient storage) {
        super(storage);
    }
}
