;   AmiJa RTG board - boot ROM and Picasso96 driver
;   Copyright (C) 2026  zolfrik
;
;   This program is free software: you can redistribute it and/or modify
;   it under the terms of the GNU General Public License as published by
;   the Free Software Foundation, either version 3 of the License, or
;   (at your option) any later version.
;
;   This program is distributed in the hope that it will be useful,
;   but WITHOUT ANY WARRANTY; without even the implied warranty of
;   MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
;   GNU General Public License for more details.
;
;   You should have received a copy of the GNU General Public License
;   along with this program.  If not, see <https://www.gnu.org/licenses/>.
;
;   SPDX-License-Identifier: GPL-3.0-or-later
;
;   -------------------------------------------------------------------------
;   The ROM of the RTG board's register card. At boot it installs the
;   Picasso96 driver library "AmiJa.card" (a resident library: rtg.library
;   opens it by name when the monitor file says BoardType=AmiJa). Every
;   driver function that has work to do hands its registers to the host
;   through the command port; the host reads and writes the BoardInfo and
;   the other structures and leaves a result in the saved d0.
;
;   Register card layout (offsets from the board base):
;     $0000  PTR   long, address of the saved registers (d0-d7/a0-a6)
;     $0004  CMD   word, the command, served at once
;     $0030  FRAMES long, vertical blanks of the board
;     $0034  IRQ   word, 1 while the vertical blank interrupt is pending;
;                  a write acknowledges it
;     $1000  this ROM (er_InitDiagVec)
;   -------------------------------------------------------------------------

ROM_OFF     equ $1000
R_PTR       equ $0000-ROM_OFF
R_CMD       equ $0004-ROM_OFF
R_FRAMES    equ $0030-ROM_OFF
R_IRQ       equ $0034-ROM_OFF

CMD_DIAG        equ 1
CMD_FINDCARD    equ 2
CMD_INITCARD    equ 3
CMD_SETSWITCH   equ 4
CMD_SETCOLORS   equ 5
CMD_SETDAC      equ 6
CMD_SETGC       equ 7
CMD_SETPANNING  equ 8
CMD_BYTESPERROW equ 9
CMD_SETDISPLAY  equ 10
CMD_RESOLVECLK  equ 11
CMD_GETCLK      equ 12
CMD_FILLRECT    equ 13
CMD_INVERTRECT  equ 14
CMD_BLITRECT    equ 15
CMD_BLITCOMPLETE equ 16
CMD_TEMPLATE    equ 17
CMD_PATTERN     equ 18
CMD_SETSPRITE   equ 19
CMD_SPRITEPOS   equ 20
CMD_SPRITEIMAGE equ 21
CMD_SPRITECOLOR equ 22
CMD_SETINTERRUPT equ 23

LVO_MakeLibrary equ -84
LVO_AddLibrary  equ -396

            org 0

romStart:
; --- DiagArea ---------------------------------------------------------------
diagArea:
            dc.b    $90,0                   ; DAC_WORDWIDE|DAC_CONFIGTIME
            dc.w    diagEnd-diagArea        ; da_Size
            dc.w    diagPoint-diagArea      ; da_DiagPoint
            dc.w    bootPoint-diagArea      ; da_BootPoint: never used
            dc.w    romName-diagArea        ; da_Name
            dc.w    0,0

; Resident tag; the host fills in the pointers at CMD_DIAG.
romTag:
            dc.w    $4AFC                   ; RTC_MATCHWORD
            dc.l    0                       ; rt_MatchTag
            dc.l    0                       ; rt_EndSkip
            dc.b    1                       ; rt_Flags = RTF_COLDSTART
            dc.b    1                       ; rt_Version
            dc.b    9                       ; rt_Type = NT_LIBRARY
            dc.b    0                       ; rt_Pri
            dc.l    0                       ; rt_Name
            dc.l    0                       ; rt_IdString
            dc.l    0                       ; rt_Init

; Called by expansion.library in the RAM copy: a0 = board, a2 = copy.
diagPoint:
            move.l  a2,$0000(a0)
            move.w  #CMD_DIAG,$0004(a0)
            moveq   #1,d0
            rts

bootPoint:
            moveq   #0,d0
            rts

romName:    dc.b    'amijartg',0
            even
diagEnd:

; --- Resident init: make and add the library ----------------------------------
romInit:
            movem.l d2-d7/a2-a6,-(sp)
            lea     libVectors(pc),a0
            suba.l  a1,a1
            suba.l  a2,a2
            moveq   #34,d0                  ; LIB_SIZE
            moveq   #0,d1
            jsr     LVO_MakeLibrary(a6)
            tst.l   d0
            beq     initDone
            move.l  d0,a1
            move.b  #9,8(a1)                ; ln_Type = NT_LIBRARY
            lea     cardName(pc),a0
            move.l  a0,10(a1)               ; ln_Name
            move.b  #6,14(a1)               ; lib_Flags = LIBF_SUMUSED|LIBF_CHANGED
            move.w  #1,20(a1)               ; lib_Version
            lea     idString(pc),a0
            move.l  a0,24(a1)               ; lib_IdString
            jsr     LVO_AddLibrary(a6)
initDone:
            movem.l (sp)+,d2-d7/a2-a6
            rts

; Library vectors, relative to the table.
libVectors:
            dc.w    -1
            dc.w    libOpen-libVectors
            dc.w    libClose-libVectors
            dc.w    libNull-libVectors
            dc.w    libNull-libVectors
            dc.w    findCard-libVectors
            dc.w    initCard-libVectors
            dc.w    -1

libOpen:
            addq.w  #1,32(a6)               ; lib_OpenCnt
            move.l  a6,d0
            rts
libClose:
            subq.w  #1,32(a6)
libNull:
            moveq   #0,d0
            rts

; --- Driver functions served by the host ------------------------------------------
findCard:   move.w  #CMD_FINDCARD,-(sp)
            bra     hostCall
initCard:   pea     cardInitDone(pc)
            move.w  #CMD_INITCARD,-(sp)
            bra     hostCall
; The host prepared HardInterrupt when the board interrupts: add it to the PORTS chain.
cardInitDone: btst  #4,186+3(a0)            ; BIF_VBLANKINTERRUPT
            beq     initRet
            movem.l d0-d1/a0-a1/a6,-(sp)
            lea     68(a0),a1               ; bi_HardInterrupt
            moveq   #3,d0                   ; INTB_PORTS
            move.l  $4.w,a6
            jsr     -168(a6)                ; AddIntServer
            movem.l (sp)+,d0-d1/a0-a1/a6
initRet:    rts
setInterrupt: move.w #CMD_SETINTERRUPT,-(sp)
            bra     hostCall

; PORTS interrupt server, a1 = BoardInfo: on the board's vertical blank, acknowledge
; it and cause the library's SoftInterrupt. Returns with Z set so the chain goes on.
vblankServer:
            lea     romStart(pc),a0
            tst.w   R_IRQ(a0)
            beq     vbNone
            move.w  d0,R_IRQ(a0)
            tst.l   90+18(a1)               ; bi_SoftInterrupt is_Code
            beq     vbNone
            move.l  a6,-(sp)
            move.l  $4.w,a6
            lea     90(a1),a1               ; bi_SoftInterrupt
            jsr     -180(a6)                ; Cause
            move.l  (sp)+,a6
vbNone:     moveq   #0,d0
            rts
setSwitch:  move.w  #CMD_SETSWITCH,-(sp)
            bra     hostCall
setColors:  move.w  #CMD_SETCOLORS,-(sp)
            bra     hostCall
setDAC:     move.w  #CMD_SETDAC,-(sp)
            bra     hostCall
setGC:      move.w  #CMD_SETGC,-(sp)
            bra     hostCall
setPanning: move.w  #CMD_SETPANNING,-(sp)
            bra     hostCall
bytesPerRow: move.w #CMD_BYTESPERROW,-(sp)
            bra     hostCall
setDisplay: move.w  #CMD_SETDISPLAY,-(sp)
            bra     hostCall
resolveClk: move.w  #CMD_RESOLVECLK,-(sp)
            bra     hostCall
getClk:     move.w  #CMD_GETCLK,-(sp)
            bra     hostCall
fillRect:   move.w  #CMD_FILLRECT,-(sp)
            bra     hostCall
invertRect: move.w  #CMD_INVERTRECT,-(sp)
            bra     hostCall
blitRect:   move.w  #CMD_BLITRECT,-(sp)
            bra     hostCall
blitComplete: move.w #CMD_BLITCOMPLETE,-(sp)
            bra     hostCall
blitTemplate: move.w #CMD_TEMPLATE,-(sp)
            bra     hostCall
blitPattern: move.w #CMD_PATTERN,-(sp)
            bra     hostCall
setSprite:  move.w  #CMD_SETSPRITE,-(sp)
            bra     hostCall
spritePos:  move.w  #CMD_SPRITEPOS,-(sp)
            bra     hostCall
spriteImage: move.w #CMD_SPRITEIMAGE,-(sp)
            bra     hostCall
spriteColor: move.w #CMD_SPRITECOLOR,-(sp)
            bra     hostCall

; The command word is on the stack above the return address. The registers
; are saved below it; the host reads them and may change the saved d0. Interrupts
; are off from the pointer to the command: another task or an interrupt calling the
; board in between would write its own pointer.
hostCall:
            movem.l d0-d7/a0-a6,-(sp)
            move.l  $4.w,a6
            jsr     -120(a6)                ; Disable
            lea     romStart(pc),a5
            move.l  sp,R_PTR(a5)
            move.w  60(sp),R_CMD(a5)
            jsr     -126(a6)                ; Enable
            movem.l (sp)+,d0-d7/a0-a6
            addq.l  #2,sp
            rts

; --- Driver functions done here -----------------------------------------------------
calcMemory:                             ; a1 = memory: the same address
            move.l  a1,d0
            rts
compatFormats:                          ; every format can share the memory
            moveq   #-1,d0
            rts
waitVSync:                              ; until the board's frame counter moves
            lea     romStart(pc),a1
            move.w  R_FRAMES+2(a1),d0
waitLoop:
            cmp.w   R_FRAMES+2(a1),d0
            beq     waitLoop
            rts
nothing:
            rts

cardName:   dc.b    'AmiJa.card',0
boardName:  dc.b    'AmiJa',0
idString:   dc.b    'AmiJa.card 1.0 (8.12.2026)',13,10,0
            even

; BoardInfo function vectors the host installs at InitCard: pairs of BoardInfo
; offset and ROM offset, ending with a zero offset. The blitter's operations are
; done at once, so WaitBlitter has nothing to wait for.
vectorTable:
            dc.w    282,setSwitch,286,setColors,290,setDAC,294,setGC
            dc.w    298,setPanning,302,bytesPerRow,306,calcMemory
            dc.w    310,compatFormats,314,setDisplay,318,resolveClk,322,getClk
            dc.w    326,nothing,330,nothing,334,nothing,338,nothing,342,nothing
            dc.w    346,waitVSync,350,setInterrupt,354,nothing
            dc.w    382,fillRect,390,invertRect,398,blitRect,406,blitTemplate
            dc.w    414,blitPattern,430,blitComplete
            dc.w    518,setSprite,522,spritePos,526,spriteImage,530,spriteColor
            dc.w    0

; --- Symbol table for the host: the last 32 bytes of the ROM --------------------------
            dc.l    romTag,romInit,romName,idString,diagEnd,vectorTable,boardName
            dc.l    vblankServer
            dc.b    'AJRT'
romEnd:
