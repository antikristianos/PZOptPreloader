package antikristianos.pzoptvehicle;

import antikristianos.pzoptpreloader.ViewpointVehicleCompatibility;
import me.zed_0xff.zombie_buddy.Patch;

/** Applied only after the selected Viewpoint driver has been verified, outside Buddy's preload scan. */
@Patch(className="zombie.characters.IsoGameCharacter",methodName="setVehicle",strictMatch=true)
public final class VehicleLookEntry {
    @Patch.OnEnter public static void before(@Patch.This zombie.characters.IsoGameCharacter actor,
            @Patch.Argument(0) zombie.vehicles.BaseVehicle vehicle,@Patch.Local("vehicleLookChanged") boolean changed){
        changed=actor.getVehicle()!=vehicle;
    }
    @Patch.OnExit public static void after(@Patch.This zombie.characters.IsoGameCharacter actor,
            @Patch.Argument(0) zombie.vehicles.BaseVehicle vehicle,@Patch.Local("vehicleLookChanged") boolean changed){
        if(changed)ViewpointVehicleCompatibility.vehicleSet(actor,vehicle);
    }
}
