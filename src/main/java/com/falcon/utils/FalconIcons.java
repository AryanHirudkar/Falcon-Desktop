package com.falcon.utils;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

public class FalconIcons {

    private FalconIcons() {
    }

    public static Icon person(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int headSize = (int) (size * 0.35);
                int headX = x + (size - headSize) / 2;
                int headY = y + (int)(size * 0.15);

                g2.drawOval(headX, headY, headSize, headSize);

                int bodyW = (int) (size * 0.7);
                int bodyH = (int) (size * 0.45);
                int bodyX = x + (size - bodyW) / 2;
                int bodyY = headY + headSize + (int)(size * 0.15);

                g2.drawArc(bodyX, bodyY, bodyW, bodyH * 2, 0, 180);

                g2.dispose();
            }

            @Override
            public int getIconWidth() { return size; }
            @Override
            public int getIconHeight() { return size; }
        };
    }

    public static Icon personPlus(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int personSize = (int)(size * 0.85);
                int offsetX = x + 1;
                int offsetY = y + (size - personSize) / 2;

                int headSize = (int) (personSize * 0.35);
                int headX = offsetX + (personSize - headSize) / 2 - 2;
                int headY = offsetY + (int)(personSize * 0.15);

                g2.drawOval(headX, headY, headSize, headSize);

                int bodyW = (int) (personSize * 0.7);
                int bodyH = (int) (personSize * 0.45);
                int bodyX = offsetX + (personSize - bodyW) / 2 - 2;
                int bodyY = headY + headSize + (int)(personSize * 0.15);

                g2.drawArc(bodyX, bodyY, bodyW, bodyH * 2, 0, 180);

                int plusSize = (int)(size * 0.35);
                int plusX = x + size - plusSize - 1;
                int plusY = y + (size - plusSize) / 2;

                g2.drawLine(plusX, plusY + plusSize / 2, plusX + plusSize, plusY + plusSize / 2);
                g2.drawLine(plusX + plusSize / 2, plusY, plusX + plusSize / 2, plusY + plusSize);

                g2.dispose();
            }

            @Override
            public int getIconWidth() { return size; }
            @Override
            public int getIconHeight() { return size; }
        };
    }

    public static Icon backArrow(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f));

                int midY = y + size / 2;
                g2.drawLine(x + 4, midY, x + size - 4, midY);
                g2.drawLine(x + 4, midY, x + size / 3, y + 4);
                g2.drawLine(x + 4, midY, x + size / 3, y + size - 4);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon email(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int pad = 2;
                int w = size - pad * 2;
                int h = (int) (w * 0.7);
                int ey = y + (size - h) / 2;

                g2.drawRoundRect(x + pad, ey, w, h, 3, 3);

                g2.drawLine(x + pad, ey, x + pad + w / 2, ey + h / 2);
                g2.drawLine(x + pad + w, ey, x + pad + w / 2, ey + h / 2);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon lock(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int bodyW = (int) (size * 0.65);
                int bodyH = (int) (size * 0.5);
                int bodyX = x + (size - bodyW) / 2;
                int bodyY = y + size - bodyH - 2;

                g2.drawRoundRect(bodyX, bodyY, bodyW, bodyH, 3, 3);

                int arcW = (int) (bodyW * 0.6);
                int arcH = (int) (size * 0.35);
                int arcX = x + (size - arcW) / 2;
                int arcY = bodyY - arcH + 1;

                g2.drawArc(arcX, arcY, arcW, arcH * 2, 0, 180);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon eye(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int midY = y + size / 2;
                int pad = 2;

                g2.drawArc(x + pad, midY - size / 4, size - pad * 2, size / 2, 0, 180);
                g2.drawArc(x + pad, midY - size / 4, size - pad * 2, size / 2, 180, 180);

                int pupilSize = size / 4;
                int pupilX = x + (size - pupilSize) / 2;
                int pupilY = midY - pupilSize / 2;
                g2.fillOval(pupilX, pupilY, pupilSize, pupilSize);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon eyeOff(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int midY = y + size / 2;
                int pad = 2;

                g2.drawArc(x + pad, midY - size / 4, size - pad * 2, size / 2, 0, 180);
                g2.drawArc(x + pad, midY - size / 4, size - pad * 2, size / 2, 180, 180);

                int pupilSize = size / 4;
                int pupilX = x + (size - pupilSize) / 2;
                int pupilY = midY - pupilSize / 2;
                g2.drawOval(pupilX, pupilY, pupilSize, pupilSize);

                g2.drawLine(x + pad, y + size - pad, x + size - pad, y + pad);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon shield(Color color, int size) {

        return new Icon() {

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {

                Graphics2D g2 = (Graphics2D) g.create();

                g2.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON
                );

                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));

                int pad = 2;
                int w = size - pad * 2;
                int h = size - pad * 2;
                int cx = x + pad + w / 2;

                // Shield outline
                int[] xPoints = {
                        cx, x + pad, x + pad, cx - w / 4, cx, cx + w / 4, x + pad + w, x + pad + w
                };
                int[] yPoints = {
                        y + pad, y + pad + h / 5, y + pad + h / 2, y + pad + h * 3 / 4, y + pad + h,
                        y + pad + h * 3 / 4, y + pad + h / 2, y + pad + h / 5
                };

                g2.drawPolygon(xPoints, yPoints, 8);

                // Checkmark inside shield
                int checkX = cx - w / 5;
                int checkY = y + pad + h / 2;
                g2.drawLine(checkX, checkY, cx - w / 10, checkY + h / 6);
                g2.drawLine(cx - w / 10, checkY + h / 6, cx + w / 5, checkY - h / 6);

                g2.dispose();

            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }

        };

    }

    public static Icon folder(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));
                
                int pad = 2;
                int w = size - pad * 2;
                int h = (int) (w * 0.75);
                int fy = y + (size - h) / 2;
                
                int[] xPoints = {x + pad, x + pad + w/3, x + pad + w/3 + 3, x + pad + w, x + pad + w, x + pad};
                int[] yPoints = {fy + h/3, fy + h/3, fy, fy, fy + h, fy + h};
                g2.drawPolygon(xPoints, yPoints, 6);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon clock(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));
                
                int pad = 2;
                g2.drawOval(x + pad, y + pad, size - pad * 2, size - pad * 2);
                g2.drawLine(x + size/2, y + size/2, x + size/2, y + pad + 3);
                g2.drawLine(x + size/2, y + size/2, x + size/2 + 4, y + size/2 + 4);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon history(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));
                
                int pad = 2;
                g2.drawArc(x + pad, y + pad, size - pad * 2, size - pad * 2, 45, 270);
                g2.drawLine(x + size/2, y + size/2, x + size/2, y + pad + 3);
                g2.drawLine(x + size/2, y + size/2, x + size/2 + 4, y + size/2 + 4);
                
                // arrow head
                g2.drawLine(x + size - pad, y + size/2, x + size - pad - 3, y + size/2 - 3);
                g2.drawLine(x + size - pad, y + size/2, x + size - pad + 3, y + size/2 - 3);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon users(Color color, int size) {
        return personPlus(color, size); // Placeholder for users
    }

    public static Icon file(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f));
                
                int pad = 4;
                int w = size - pad * 2;
                int h = size - pad * 2;
                
                int[] xPoints = {x + pad, x + pad + w - 4, x + pad + w, x + pad + w, x + pad};
                int[] yPoints = {y + pad, y + pad, y + pad + 4, y + pad + h, y + pad + h};
                g2.drawPolygon(xPoints, yPoints, 5);
                g2.drawLine(x + pad + w - 4, y + pad, x + pad + w - 4, y + pad + 4);
                g2.drawLine(x + pad + w - 4, y + pad + 4, x + pad + w, y + pad + 4);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }


    public static Icon chevronRight(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = (int)(size * 0.35);
                int w = (int)(size * 0.3);
                int h = (int)(size * 0.4);
                int cx = x + (size - w) / 2;
                int cy = y + (size - h) / 2;
                g2.drawPolyline(new int[]{cx, cx + w, cx}, new int[]{cy, cy + h/2, cy + h}, 3);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon chevronDown(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = (int)(size * 0.35);
                int w = (int)(size * 0.4);
                int h = (int)(size * 0.3);
                int cx = x + (size - w) / 2;
                int cy = y + (size - h) / 2;
                g2.drawPolyline(new int[]{cx, cx + w/2, cx + w}, new int[]{cy, cy + h, cy}, 3);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon camera(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                
                int pad = (int)(size * 0.2);
                int w = size - pad * 2;
                int h = (int)(w * 0.75);
                int cx = x + pad;
                int cy = y + (size - h) / 2 + 2;
                
                g2.drawRoundRect(cx, cy, w, h, 4, 4);
                g2.drawArc(cx + w/2 - 3, cy + h/2 - 3, 6, 6, 0, 360);
                g2.drawLine(cx + 3, cy - 2, cx + 7, cy - 2);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon plus(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                
                int pad = (int)(size * 0.25);
                int center = size / 2;
                
                g2.drawLine(x + center, y + pad, x + center, y + size - pad);
                g2.drawLine(x + pad, y + center, x + size - pad, y + center);
                
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

        public static Icon edit(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                
                int pad = (int)(size * 0.2);
                int br = size - pad; 
                
                // Pencil outline
                g2.drawLine(x + br - 4, y + pad, x + br, y + pad + 4); 
                g2.drawLine(x + br, y + pad + 4, x + pad + 4, y + br);
                g2.drawLine(x + pad + 4, y + br, x + pad, y + br);
                g2.drawLine(x + pad, y + br, x + pad, y + br - 4);
                g2.drawLine(x + pad, y + br - 4, x + br - 4, y + pad);

                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon settings(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                double cx = x + size / 2.0;
                double cy = y + size / 2.0;
                double rOuter = size * 0.30;
                double rTooth = size * 0.44;
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    g2.drawLine((int) Math.round(cx + Math.cos(a) * rOuter), (int) Math.round(cy + Math.sin(a) * rOuter),
                                (int) Math.round(cx + Math.cos(a) * rTooth), (int) Math.round(cy + Math.sin(a) * rTooth));
                }
                int d = (int) Math.round(rOuter * 2);
                g2.drawOval((int) Math.round(cx - rOuter), (int) Math.round(cy - rOuter), d, d);
                int inner = (int) Math.round(size * 0.24);
                g2.drawOval((int) Math.round(cx - inner / 2.0), (int) Math.round(cy - inner / 2.0), inner, inner);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }


    public static Icon pin(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int midX = x + size / 2;
                int topY = y + 2;
                int headW = Math.max(3, size * 5 / 10);
                int neckW = Math.max(2, size * 3 / 10);
                int baseW = Math.max(4, size * 6 / 10);
                int bodyBottom = y + size * 6 / 10;
                g2.drawLine(midX - headW / 2, topY, midX + headW / 2, topY);
                g2.drawLine(midX - neckW / 2, topY, midX - neckW / 2, bodyBottom - 2);
                g2.drawLine(midX + neckW / 2, topY, midX + neckW / 2, bodyBottom - 2);
                g2.drawLine(midX - baseW / 2, bodyBottom - 2, midX + baseW / 2, bodyBottom - 2);
                g2.drawLine(midX, bodyBottom - 2, midX, y + size - 2);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon diff(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = Math.max(2, size / 6);
                int w = (size - 3 * pad) / 2;
                int h = size - 2 * pad;
                g2.drawRect(x + pad, y + pad, w, h);
                g2.drawRect(x + pad + w + pad / 2, y + pad, w, h);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon star(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                double cx = x + size / 2.0;
                double cy = y + size / 2.0 + size * 0.04;
                double ro = size * 0.46;
                double ri = size * 0.20;
                java.awt.geom.Path2D.Double p = new java.awt.geom.Path2D.Double();
                for (int i = 0; i < 10; i++) {
                    double r = (i % 2 == 0) ? ro : ri;
                    double a = -Math.PI / 2 + Math.PI / 5 * i;
                    double px = cx + Math.cos(a) * r;
                    double py = cy + Math.sin(a) * r;
                    if (i == 0) p.moveTo(px, py); else p.lineTo(px, py);
                }
                p.closePath();
                g2.draw(p);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon logout(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int p = Math.max(2, size / 7);
                int doorW = (int) (size * 0.45);
                // Door frame (open on the right)
                g2.drawLine(x + p + doorW, y + p, x + p, y + p);
                g2.drawLine(x + p, y + p, x + p, y + size - p);
                g2.drawLine(x + p, y + size - p, x + p + doorW, y + size - p);
                // Arrow pointing out
                int midY = y + size / 2;
                int ax1 = x + (int) (size * 0.40);
                int ax2 = x + size - p;
                int head = Math.max(3, size / 4);
                g2.drawLine(ax1, midY, ax2, midY);
                g2.drawLine(ax2, midY, ax2 - head, midY - head);
                g2.drawLine(ax2, midY, ax2 - head, midY + head);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }
        public static Icon bell(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                int cx = x + size / 2;
                int cy = y + size / 2;
                int w = size / 2;
                int h = size / 2;
                
                // Simple bell shape
                g2.fillArc(cx - w/2, cy - h/2, w, h, 0, 180);
                g2.fillRect(cx - w/2, cy, w, h/2);
                g2.fillOval(cx - w/4, cy + h/2 - 2, w/2, h/3);
                g2.dispose();
            }

            @Override
            public int getIconWidth() { return size; }

            @Override
            public int getIconHeight() { return size; }
        };
    }
    public static Icon check(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int[] px = { (int)(x + size*0.2), (int)(x + size*0.45), (int)(x + size*0.8) };
                int[] py = { (int)(y + size*0.55), (int)(y + size*0.75), (int)(y + size*0.3) };
                g2.drawPolyline(px, py, 3);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }
    public static javax.swing.Icon download(java.awt.Color color, int size) {
        return new javax.swing.Icon() {
            @Override public void paintIcon(java.awt.Component c, java.awt.Graphics g, int x, int y) {
                java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
                g2.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new java.awt.BasicStroke(1.5f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                int cx = x + size/2; int cy = y + size/2;
                g2.drawLine(cx, cy - 4, cx, cy + 4);
                g2.drawLine(cx - 3, cy + 1, cx, cy + 4);
                g2.drawLine(cx + 3, cy + 1, cx, cy + 4);
                g2.drawLine(cx - 5, cy + 7, cx + 5, cy + 7);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon listView(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = Math.max(2, size / 6);
                int dotX = x + pad;
                int lineX1 = x + pad + 4;
                int lineX2 = x + size - pad;
                int y1 = y + pad + 1;
                int y2 = y + size / 2;
                int y3 = y + size - pad - 1;
                g2.fillOval(dotX - 1, y1 - 1, 2, 2);
                g2.fillOval(dotX - 1, y2 - 1, 2, 2);
                g2.fillOval(dotX - 1, y3 - 1, 2, 2);
                g2.drawLine(lineX1, y1, lineX2, y1);
                g2.drawLine(lineX1, y2, lineX2, y2);
                g2.drawLine(lineX1, y3, lineX2, y3);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    public static Icon gridView(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = Math.max(2, size / 6);
                int gap = Math.max(2, size / 7);
                int cell = (size - pad * 2 - gap) / 2;
                int x1 = x + pad;
                int x2 = x1 + cell + gap;
                int y1 = y + pad;
                int y2 = y1 + cell + gap;
                g2.drawRoundRect(x1, y1, cell, cell, 2, 2);
                g2.drawRoundRect(x2, y1, cell, cell, 2, 2);
                g2.drawRoundRect(x1, y2, cell, cell, 2, 2);
                g2.drawRoundRect(x2, y2, cell, cell, 2, 2);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }
}