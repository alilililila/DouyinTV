package com.android.douyin.tv.ui;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.HashMap;

/**
 * 抖音官方侧栏图标：path 数据直接取自抖音网页版（live.douyin.com 视频右侧操作栏）的 SVG。
 * COMMENT / SHARE / MORE / HEART / STAR 这五个换成官方形状，其余图标仍走 IconDrawable 的手绘实现。
 * Path 只在第一次用到时解析并缓存，之后每帧只是 drawPath。
 */
final class OfficialIcons {
    private static final HashMap<Integer, Path> CACHE = new HashMap<Integer, Path>();

    /** 评论：实心气泡 + 三个圆孔（官方 path，24 网格）。 */
    private static final String D_COMMENT =
            "M18.8571 17.3202C20.8406 15.3333 22 13.2638 22 10.8541C22 5.96406 17.5232 2 12 2C6.47686 2 2 5.96406"
            + " 2 10.8542C2 16.8002 8 19.2002 11.429 19.2002V20.7211C11.429 22.3041 12.3493 22.1732 13.1196 21.7347"
            + "C14.586 20.9 17.4106 18.7693 18.8571 17.3202ZM8.57142 11.0778C8.57142 11.8619 7.93154 12.4971 7.1422"
            + " 12.4971C6.35418 12.4971 5.71427 11.8619 5.71427 11.0778C5.71427 10.2953 6.35418 9.66007 7.1422 9.66"
            + "007C7.93154 9.66007 8.57142 10.2953 8.57142 11.0778ZM12 12.4971C11.2112 12.4971 10.5715 11.8619 10.5"
            + "715 11.0778C10.5715 10.2953 11.2111 9.66007 12 9.66007C12.789 9.66007 13.4286 10.2953 13.4286 11.077"
            + "8C13.4286 11.8619 12.789 12.4971 12 12.4971ZM18.2857 11.0778C18.2857 11.8619 17.6467 12.4971 16.8575"
            + " 12.4971C16.0683 12.4971 15.4284 11.8619 15.4285 11.0778C15.4285 10.2953 16.0683 9.66007 16.8575 9.6"
            + "6007C17.6467 9.66007 18.2857 10.2953 18.2857 11.0778Z";

    /** 分享：官方分享箭头（36 网格）。 */
    private static final String D_SHARE =
            "M21.8839 9.41656C20.675 8.26037 18.67 9.11717 18.67 10.7899V13.186C18.5357 13.186 18.4029 13.1872 18"
            + ".2714 13.1895C16.8626 13.1517 12.0185 13.3097 8.61024 16.9648C6.24883 19.4974 5.18753 23.5267 5.2528"
            + "3 25.606C5.19102 27.6796 6.15808 27.4932 6.41822 27.0157C9.39378 21.554 18.67 23.2251 18.67 23.2251V"
            + "25.4897C18.67 27.1268 20.6019 27.9978 21.8286 26.9138L29.8176 19.855C30.6512 19.1185 30.6767 17.8265"
            + " 29.8728 17.0576L21.8839 9.41656Z";

    /** 点赞：官方爱心（抖音 lottie 导出的路径，坐标很大，使用时统一缩放到 24 网格）。 */
    private static final String D_HEART =
            "M453.0360107421875,88.71199798583984 C493.77398681640625,30.663999557495117 560.6599731445312,0 634."
            + "2509765625,0 C774.4030151367188,0 890.9719848632812,121.58999633789062 890.9719848632812,266.1369934"
            + "082031 C890.9719848632812,266.1549987792969 890.9719848632812,266.1730041503906 890.9719848632812,26"
            + "6.1910095214844 C890.9810180664062,266.1709899902344 890.9910278320312,266.1510009765625 891,266.131"
            + "0119628906 C891,270.25201416015625 890.9299926757812,273.37200927734375 890.8779907226562,275.667999"
            + "2675781 C890.8060302734375,278.8190002441406 890.77001953125,280.4159851074219 891,280.9159851074219"
            + " C890.468994140625,311.3190002441406 885.2219848632812,336.43798828125 875.8989868164062,369.6279907"
            + "2265625 C870.6090087890625,375.5880126953125 865.6939697265625,386.81201171875 860.7979736328125,399"
            + ".1990051269531 C853.073974609375,411.1969909667969 850.1510009765625,417.0090026855469 845.697021484"
            + "375,428.7699890136719 C841.1519775390625,436.39898681640625 836.323974609375,444.06298828125 831.244"
            + "9951171875,451.7439880371094 C793.7960205078125,508.54400634765625 743.7080078125,565.073974609375 6"
            + "93.6669921875,615.2520141601562 C615.3359985351562,694.2769775390625 535.5440063476562,760.057983398"
            + "4375 500.8320007324219,788.6749877929688 C491.24700927734375,796.5759887695312 485.1000061035156,801"
            + ".6439819335938 483.3680114746094,803.375 C471.0669860839844,815.677978515625 458.7650146484375,815.9"
            + "860229492188 446.4630126953125,815.9940185546875 C446.1390075683594,815.9979858398438 445.8139953613"
            + "281,816 445.4859924316406,816 C420.25,816 407.6319885253906,803.3809814453125 395.0140075683594,790."
            + "7630004882812 C394.0509948730469,789.7999877929688 391.60101318359375,787.7789916992188 387.85800170"
            + "89844,784.7830200195312 C349.625,756.5999755859375 263.58599853515625,687.7860107421875 182.74200439"
            + "453125,604.7830200195312 C121.06600189208984,542.02001953125 61.62200164794922,470.0069885253906 29."
            + "091999053955078,399.5880126953125 C16.474000930786133,374.35101318359375 0.7310000061988831,314.2640"
            + "075683594 0,280.9219970703125 C0.26899999380111694,280.6549987792969 0.22699999809265137,279.0490112"
            + "3046875 0.14399999380111694,275.843994140625 C0.08299999684095383,273.49798583984375 0,270.296997070"
            + "3125 0,266.1369934082031 C0,121.52400207519531 116.50199890136719,0 256.72100830078125,0 C330.178985"
            + "5957031,0 397.1310119628906,30.663999557495117 453.0360107421875,88.71199798583984z";

    /** 收藏：官方五角星（同上，坐标空间 100×100）。 */
    private static final String D_STAR =
            "M43.79199981689453,4.316999912261963 C45.93899917602539,-1.4390000104904175 54.06100082397461,-1.439"
            + "0000104904175 56.20800018310547,4.316999912261963 C56.20800018310547,4.316999912261963 65.9270019531"
            + "25,30.375 65.927001953125,30.375 C65.927001953125,30.375 93.6510009765625,31.59000015258789 93.65100"
            + "09765625,31.59000015258789 C99.7750015258789,31.857999801635742 102.28500366210938,39.60200119018555"
            + " 97.48799896240234,43.428001403808594 C97.48799896240234,43.428001403808594 75.77100372314453,60.747"
            + "00164794922 75.77100372314453,60.74700164794922 C75.77100372314453,60.74700164794922 83.185997009277"
            + "34,87.55599975585938 83.18599700927734,87.55599975585938 C84.8239974975586,93.47799682617188 78.2529"
            + "9835205078,98.26399993896484 73.14099884033203,94.87200164794922 C73.14099884033203,94.8720016479492"
            + "2 50,79.51799774169922 50,79.51799774169922 C50,79.51799774169922 26.858999252319336,94.872001647949"
            + "22 26.858999252319336,94.87200164794922 C21.746999740600586,98.26399993896484 15.175999641418457,93."
            + "47799682617188 16.81399917602539,87.55599975585938 C16.81399917602539,87.55599975585938 24.229000091"
            + "552734,60.74700164794922 24.229000091552734,60.74700164794922 C24.229000091552734,60.74700164794922 "
            + "2.51200008392334,43.428001403808594 2.51200008392334,43.428001403808594 C-2.2850000858306885,39.6020"
            + "0119018555 0.22499999403953552,31.857999801635742 6.348999977111816,31.59000015258789 C6.34899997711"
            + "1816,31.59000015258789 34.073001861572266,30.375 34.073001861572266,30.375 C34.073001861572266,30.37"
            + "5 43.79199981689453,4.316999912261963 43.79199981689453,4.316999912261963z";

    private OfficialIcons() {
    }

    static boolean has(int type) {
        return type == IconView.COMMENT || type == IconView.SHARE
                || type == IconView.MORE || type == IconView.HEART || type == IconView.STAR;
    }

    static void draw(Canvas canvas, Paint paint, int type, int color, boolean filled) {
        Path p = path(type);
        if (p == null) return;
        paint.setColor(color);
        paint.setPathEffect(null);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        // 抖音官方的心/星无论点没点都是实心，只靠颜色区分（未点是白色，点了是红色）
        paint.setStyle(Paint.Style.FILL);
        canvas.drawPath(p, paint);
    }

    private static Path path(int type) {
        Path cached = CACHE.get(type);
        if (cached != null) return cached;
        Path p = build(type);
        if (p != null) CACHE.put(type, p);
        return p;
    }

    private static Path build(int type) {
        switch (type) {
            case IconView.COMMENT: {
                Path bubble = parse(D_COMMENT);
                Path dots = new Path();
                // 官方三个点的圆心和半径（24 网格坐标）
                dots.addCircle(7.1422f, 11.0778f, 1.43f, Path.Direction.CW);
                dots.addCircle(12f, 11.0778f, 1.43f, Path.Direction.CW);
                dots.addCircle(16.8575f, 11.0778f, 1.43f, Path.Direction.CW);
                bubble.op(dots, Path.Op.DIFFERENCE);
                return bubble;
            }
            case IconView.SHARE:
                return fit(parse(D_SHARE), 21f);
            case IconView.MORE: {
                // 官方的「更多」就是三个实心点，没有外圈
                Path p = new Path();
                p.addCircle(7.85f, 11.85f, 1.19f, Path.Direction.CW);
                p.addCircle(11.85f, 11.85f, 1.19f, Path.Direction.CW);
                p.addCircle(14.96f, 11.85f, 1.19f, Path.Direction.CW);
                Matrix m = new Matrix();
                m.setTranslate(0.6f, 0.15f);
                p.transform(m);
                return p;
            }
            case IconView.HEART:
                // 与评论气泡同宽（评论官方 path 本身占 20 格），避免爱心看着比评论大一圈
                return fit(parse(D_HEART), 20f);
            case IconView.STAR:
                return fit(parse(D_STAR), 21f);
            default:
                return null;
        }
    }

    /** 等比缩放到 sizeUnits 的方框里，并居中到 24 网格中心。 */
    private static Path fit(Path src, float sizeUnits) {
        RectF b = new RectF();
        src.computeBounds(b, true);
        if (b.width() <= 0f || b.height() <= 0f) return src;
        float s = sizeUnits / Math.max(b.width(), b.height());
        Matrix m = new Matrix();
        m.setScale(s, s);
        src.transform(m);
        b.setEmpty();
        src.computeBounds(b, true);
        src.offset(12f - b.centerX(), 12f - b.centerY());
        return src;
    }

    /**
     * 极简 SVG path 解析：支持 M/L/H/V/C/S/Q/T/Z 及其相对形式（官方这几个图标的 path 只用到这些）。
     * 不引入第三方库，也不用隐藏 API，4.4 上直接可用。
     */
    private static Path parse(String d) {
        Path path = new Path();
        int i = 0, len = d.length();
        char cmd = 0;
        float x = 0f, y = 0f, startX = 0f, startY = 0f;
        float ctrlX = 0f, ctrlY = 0f;
        char prev = 0;
        while (i < len) {
            char ch = d.charAt(i);
            if (ch == ' ' || ch == ',' || ch == '\n' || ch == '\t' || ch == '\r') { i++; continue; }
            if (Character.isLetter(ch)) {
                cmd = ch;
                prev = Character.toUpperCase(ch);
                i++;
                if (prev == 'Z') {
                    path.close();
                    x = startX;
                    y = startY;
                    prev = 'Z';
                }
                continue;
            }
            int need = need(cmd);
            if (need == 0) { i++; continue; }
            float[] v = new float[7];
            int got = 0;
            while (got < need && i < len) {
                char c2 = d.charAt(i);
                if (c2 == ' ' || c2 == ',' || c2 == '\n' || c2 == '\t' || c2 == '\r') { i++; continue; }
                if (Character.isLetter(c2)) break;
                int st = i;
                if (c2 == '-' || c2 == '+') i++;
                while (i < len) {
                    char c3 = d.charAt(i);
                    if (Character.isDigit(c3) || c3 == '.') i++;
                    else break;
                }
                if (i > st) v[got++] = Float.parseFloat(d.substring(st, i));
                else break;
            }
            if (got < need) break;
            boolean rel = Character.isLowerCase(cmd);
            char up = Character.toUpperCase(cmd);
            switch (up) {
                case 'M': {
                    float nx = rel ? x + v[0] : v[0];
                    float ny = rel ? y + v[1] : v[1];
                    path.moveTo(nx, ny);
                    x = startX = nx;
                    y = startY = ny;
                    cmd = rel ? 'l' : 'L';   // 后续坐标按直线处理
                    prev = 'L';
                    break;
                }
                case 'L': {
                    float nx = rel ? x + v[0] : v[0];
                    float ny = rel ? y + v[1] : v[1];
                    path.lineTo(nx, ny);
                    x = nx;
                    y = ny;
                    break;
                }
                case 'H': {
                    float nx = rel ? x + v[0] : v[0];
                    path.lineTo(nx, y);
                    x = nx;
                    break;
                }
                case 'V': {
                    float ny = rel ? y + v[0] : v[0];
                    path.lineTo(x, ny);
                    y = ny;
                    break;
                }
                case 'C': {
                    float x1 = rel ? x + v[0] : v[0], y1 = rel ? y + v[1] : v[1];
                    float x2 = rel ? x + v[2] : v[2], y2 = rel ? y + v[3] : v[3];
                    float x3 = rel ? x + v[4] : v[4], y3 = rel ? y + v[5] : v[5];
                    path.cubicTo(x1, y1, x2, y2, x3, y3);
                    ctrlX = x2;
                    ctrlY = y2;
                    x = x3;
                    y = y3;
                    break;
                }
                case 'S': {
                    float x1 = prev == 'C' || prev == 'S' ? 2f * x - ctrlX : x;
                    float y1 = prev == 'C' || prev == 'S' ? 2f * y - ctrlY : y;
                    float x2 = rel ? x + v[0] : v[0], y2 = rel ? y + v[1] : v[1];
                    float x3 = rel ? x + v[2] : v[2], y3 = rel ? y + v[3] : v[3];
                    path.cubicTo(x1, y1, x2, y2, x3, y3);
                    ctrlX = x2;
                    ctrlY = y2;
                    x = x3;
                    y = y3;
                    break;
                }
                case 'Q': {
                    float x1 = rel ? x + v[0] : v[0], y1 = rel ? y + v[1] : v[1];
                    float x2 = rel ? x + v[2] : v[2], y2 = rel ? y + v[3] : v[3];
                    path.quadTo(x1, y1, x2, y2);
                    ctrlX = x1;
                    ctrlY = y1;
                    x = x2;
                    y = y2;
                    break;
                }
                case 'T': {
                    float x1 = prev == 'Q' || prev == 'T' ? 2f * x - ctrlX : x;
                    float y1 = prev == 'Q' || prev == 'T' ? 2f * y - ctrlY : y;
                    float x2 = rel ? x + v[0] : v[0], y2 = rel ? y + v[1] : v[1];
                    path.quadTo(x1, y1, x2, y2);
                    ctrlX = x1;
                    ctrlY = y1;
                    x = x2;
                    y = y2;
                    break;
                }
                default:
                    break;
            }
            prev = up;
        }
        return path;
    }

    private static int need(char cmd) {
        switch (Character.toUpperCase(cmd)) {
            case 'M':
            case 'L':
            case 'T':
                return 2;
            case 'H':
            case 'V':
                return 1;
            case 'C':
                return 6;
            case 'S':
            case 'Q':
                return 4;
            case 'Z':
                return 0;
            default:
                return 0;
        }
    }
}