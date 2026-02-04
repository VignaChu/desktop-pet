import cv2
import numpy as np
import os

def split_and_remove_white_edges(image_path, output_dir="output"):
    img = cv2.imread(image_path)
    if img is None:
        print(f"错误：无法读取图片 '{image_path}'")
        return

    # 1. 寻找白色背景区域
    gray = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    _, thresh = cv2.threshold(gray, 240, 255, cv2.THRESH_BINARY)
    contours, _ = cv2.findContours(thresh, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)

    if not os.path.exists(output_dir):
        os.makedirs(output_dir)

    count = 0
    for cnt in contours:
        x, y, w, h = cv2.boundingRect(cnt)
        
        # 过滤掉文字，只保留大的色块
        if w > 50 and h > 50:
            # --- 优化点 1: 裁剪边界向内收缩 ---
            # 舍弃方块最外围的 2 像素，防止白边残留
            margin = 2
            sprite = img[y+margin : y+h-margin, x+margin : x+w-margin]
            
            # --- 优化点 2: 转换为 BGRA 并处理透明度 ---
            rgba = cv2.cvtColor(sprite, cv2.COLOR_BGR2BGRA)
            
            # 针对白色背景的掩码：更激进的阈值 (220)
            # 只要 BGR 三个通道的值都大于 220，就认为是背景
            white_mask = np.all(sprite >= [220, 220, 220], axis=-1)
            
            # 针对边缘进行“腐蚀”式的透明处理
            # 这一步会把乌鸦边缘那些灰白色的过渡像素也变透明
            kernel = np.ones((3, 3), np.uint8)
            eroded_mask = cv2.dilate(white_mask.astype(np.uint8), kernel, iterations=1)
            
            rgba[eroded_mask == 1, 3] = 0

            file_name = f"output_{count}.png"
            cv2.imwrite(os.path.join(output_dir, file_name), rgba)
            print(f"已生成图: {file_name}")
            count += 1

    print(f"\n处理完毕！共导出 {count} 张完美透明素材。")

# 执行
split_and_remove_white_edges(r"Akong.jpg")