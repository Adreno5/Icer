import com.google.gson.Gson;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.boat.BoatModel;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Run only on the owner's PC. Bake their installed client model, including UVs and pivots. */
class ReadBoat {
    record Part(float[] pivot, float[] angles, List<float[]> vertices) {}

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        ModelPart root = BoatModel.createBoatModel().bakeRoot();
        var childField = ModelPart.class.getDeclaredField("children");
        var cubeField = ModelPart.class.getDeclaredField("cubes");
        childField.setAccessible(true);
        cubeField.setAccessible(true);
        var children = (Map<String, ModelPart>)childField.get(root);
        var result = new TreeMap<String, Part>();
        for (var entry : children.entrySet()) {
            ModelPart part = entry.getValue();
            var vertices = new ArrayList<float[]>();
            for (var box : (List<ModelPart.Cube>)cubeField.get(part)) {
                for (var face : box.polygons) {
                    for (int i : new int[]{0,1,2,0,2,3}) {
                        var v = face.vertices()[i];
                        vertices.add(new float[]{v.worldX(),v.worldY(),v.worldZ(),v.u(),v.v()});
                    }
                }
            }
            result.put(entry.getKey(), new Part(new float[]{part.x/16,part.y/16,part.z/16},
                new float[]{part.xRot,part.yRot,part.zRot}, vertices));
        }
        if (!result.keySet().containsAll(List.of("bottom","left_paddle","right_paddle")))
            throw new IllegalStateException("Unexpected client boat model " + result.keySet());
        Files.writeString(Path.of(args[0]),new Gson().toJson(result));
    }
}
