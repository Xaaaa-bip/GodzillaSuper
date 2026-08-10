//
// Source code recreated from a .class file by IntelliJ IDEA
// (powered by FernFlower decompiler)
//

package shells.plugins.java;

import core.annotation.PluginAnnotation;
import shells.plugins.generic.ShellcodeLoader;

@PluginAnnotation(
        payloadName = "JavaDynamicPayload",
        Name = "Useradd",
        DisplayName = "Useradd"
)
public class Useradd extends shells.plugins.generic.Useradd {
    public Useradd() {

    }

    protected ShellcodeLoader getShellcodeLoader() {
        return (ShellcodeLoader) this.shellEntity.getFrame().getPlugin("ShellcodeLoader");
    }

    protected ShellcodeLoader createLoader() {
        try {
            ShellcodeLoader loader = new shells.plugins.java.ShellcodeLoader();
            loader.init(this.shellEntity);
            return loader;
        } catch (Throwable t) {
            return null;
        }
    }
}
