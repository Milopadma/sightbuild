package com.sightbuild.client.mixin;

import com.sightbuild.client.SightbuildClient;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
	@Inject(method = "handleBlockChangedAck", at = @At("RETURN"))
	private void sightbuild$placementAcknowledged(int sequence, CallbackInfo callback) {
		SightbuildClient.placementAcknowledged((ClientLevel) (Object) this, sequence);
	}
}
