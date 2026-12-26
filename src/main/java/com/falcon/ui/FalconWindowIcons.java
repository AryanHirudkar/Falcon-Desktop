package com.falcon.ui;

import java.awt.Image;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import javax.swing.ImageIcon;

final class FalconWindowIcons {
    static final List<Image> IMAGES = Arrays.stream(new int[]{16, 24, 32, 48, 64, 128, 256})
            .mapToObj(size -> FalconWindowIcons.class.getResource("/images/windows-icon/" + size + ".png"))
            .filter(Objects::nonNull)
            .map(resource -> new ImageIcon(resource).getImage())
            .toList();

    private FalconWindowIcons() {
    }
}
