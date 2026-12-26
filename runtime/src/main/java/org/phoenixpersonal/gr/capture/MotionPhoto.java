package org.phoenixpersonal.gr.capture;

import android.content.Context;
import java.io.IOException;
import java.util.function.Consumer;
import org.phoenixpersonal.gr.color.ColorRecipe;

/** Shared by the single OEM output and the optional independent copy. */
final class MotionPhoto {
    static CameraJpegCapture.GradedImage grade(Context context,ColorRecipe recipe,byte[] original,
            boolean steady,int limit,Consumer<String> stage) throws IOException {
        return grade(context,recipe,original,steady,limit,stage,Long.MAX_VALUE);
    }
    static CameraJpegCapture.GradedImage grade(Context context,ColorRecipe recipe,byte[] original,
            boolean steady,int limit,Consumer<String> stage,long deadline) throws IOException {
        MotionCodec.temperature(context);
        MotionEnvelope motion=MotionEnvelope.parse(original);
        StillPixelGrade look=StillPixelGrade.prepare(recipe,StillPixelGrade.BALANCED,
                () -> CameraJpegCapture.loadBase(context,recipe));
        CameraJpegCapture.GradedImage cover=CameraJpegCapture.gradeImage(motion.jpeg(),stage,99,()->look);
        stage.accept("motion_cover");
        byte[] clip=new MotionCodec(context,deadline).render(motion,look,steady);
        stage.accept("motion_video");
        byte[] bytes=motion.join(cover.jpeg,clip,limit);
        stage.accept("motion_rejoined");
        return new CameraJpegCapture.GradedImage(cover.width,cover.height,bytes);
    }
}
