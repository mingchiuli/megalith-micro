package wiki.chiu.micro.common.rpc.storage;

/** Shared image handling; callers own authorization and the object name prefix. */
public abstract class ImageStorageAdapter {

    private final ObjectStorageClient storage;

    protected ImageStorageAdapter(ObjectStorageClient storage) {
        this.storage = storage;
    }

    public final String storeImage(String objectName, byte[] content) {
        var image = ImageUploadValidator.validate(content);
        return storage.put(objectName + "." + image.extension(), image.content(), image.contentType());
    }

    public final String objectName(String url) {
        return storage.objectName(url);
    }

    public final void delete(String objectName) {
        storage.delete(objectName);
    }
}
