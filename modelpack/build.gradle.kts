// The chat model as one install-time asset pack. Play hands it to the base app as ordinary assets, so there is no
// delivery library, no permission and no service. The weights are never committed; make fetch-model puts the file at
// src/main/assets/models/gnomon-chat.gguf on the developer's machine (see docs/MODELS.md).
plugins {
    id("com.android.asset-pack")
}

assetPack {
    packName.set("modelpack")
    dynamicDelivery {
        deliveryType.set("install-time")
    }
}
